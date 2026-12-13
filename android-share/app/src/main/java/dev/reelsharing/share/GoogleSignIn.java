package dev.reelsharing.share;

import android.app.Activity;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.credentials.Credential;
import androidx.credentials.CredentialManager;
import androidx.credentials.CredentialManagerCallback;
import androidx.credentials.GetCredentialRequest;
import androidx.credentials.GetCredentialResponse;
import androidx.credentials.exceptions.GetCredentialCancellationException;
import androidx.credentials.exceptions.GetCredentialException;

import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption;
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.concurrent.Executor;

/**
 * Signing in inside the app: Google's own account sheet (Credential Manager), then the id token
 * goes to Supabase (grant_type=id_token). The nonce's hash goes to Google and the nonce itself to
 * Supabase, which checks they match, so a token can't be replayed.
 * Anything that doesn't work here (no Google Play services, no client id in this build, the
 * account service refusing) falls back to the browser sign-in, which always works.
 */
final class GoogleSignIn {
    private static final String TAG = "ReelSharing";
    private static final String ID_TOKEN = "com.google.android.libraries.identity.googleid.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL";
    private static final String SIWG = "com.google.android.libraries.identity.googleid.TYPE_GOOGLE_ID_TOKEN_SIWG_CREDENTIAL";

    interface Done {
        /** Google picked an account; the account is being opened (show "Getting your saves"). */
        void opening();
        void signedIn();
        /** Use the browser sign-in instead. */
        void useBrowser();
        /** The person closed Google's sheet: stay where we are. */
        void cancelled();
        void failed(String why);
    }

    private GoogleSignIn() {}

    static boolean available() {
        return !BuildConfig.GOOGLE_CLIENT_ID.isEmpty();
    }

    static void start(Activity activity, ReelClient client, Done done) {
        if (!available()) {
            done.useBrowser();
            return;
        }
        String nonce = nonce();
        GetSignInWithGoogleOption option = new GetSignInWithGoogleOption.Builder(BuildConfig.GOOGLE_CLIENT_ID)
                .setNonce(sha256(nonce))
                .build();
        GetCredentialRequest request = new GetCredentialRequest.Builder().addCredentialOption(option).build();
        Handler main = new Handler(Looper.getMainLooper());
        Executor onMain = main::post;
        CredentialManager manager;
        try {
            manager = CredentialManager.Companion.create(activity);
        } catch (RuntimeException e) {
            done.useBrowser();
            return;
        }
        manager.getCredentialAsync(activity, request, new CancellationSignal(), onMain,
                new CredentialManagerCallback<GetCredentialResponse, GetCredentialException>() {
                    @Override public void onResult(GetCredentialResponse response) {
                        Credential credential = response.getCredential();
                        String type = credential.getType();
                        if (!ID_TOKEN.equals(type) && !SIWG.equals(type)) {
                            done.useBrowser();
                            return;
                        }
                        String token;
                        try {
                            Bundle data = credential.getData();
                            token = GoogleIdTokenCredential.Companion.createFrom(data).getIdToken();
                        } catch (RuntimeException e) {
                            done.useBrowser();
                            return;
                        }
                        done.opening();
                        ReelClient.IO.execute(() -> {
                            try {
                                client.completeGoogle(token, nonce);
                                main.post(done::signedIn);
                            } catch (ReelClient.AuthRejected e) {
                                // Supabase doesn't accept this app's Google tokens (yet): the browser still works.
                                Log.w(TAG, "Google token refused; using the browser sign-in");
                                main.post(done::useBrowser);
                            } catch (Exception e) {
                                main.post(() -> done.failed("Couldn't reach ReelSharing. Check your connection and try again."));
                            }
                        });
                    }

                    @Override public void onError(GetCredentialException e) {
                        if (e instanceof GetCredentialCancellationException) {
                            done.cancelled();
                            return;
                        }
                        Log.w(TAG, "Google sign-in sheet: " + e.getClass().getSimpleName() + ". Using the browser.");
                        done.useBrowser();
                    }
                });
    }

    private static String nonce() {
        byte[] b = new byte[32];
        new SecureRandom().nextBytes(b);
        return hex(b);
    }

    static String sha256(String value) {
        try {
            return hex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);   // every Android has SHA-256
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) out.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        return out.toString();
    }
}
