package dev.reelsharing.share;

import android.content.Context;
import android.net.Uri;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import javax.net.ssl.HttpsURLConnection;

final class ReelClient {
    static final String REDIRECT = "dev.reelsharing.share://auth/callback";
    private static final String SESSION = "session";
    private static final String PKCE = "pkce";
    private static final String RETURN_SHARE = "return-share";
    private static final String LOGIN_ORIGIN = "login-origin";
    /** Which screen started sign-in, so the callback can return to it. */
    static final String ORIGIN_SHARE = "share";
    static final String ORIGIN_APP = "app";
    // Android can deliver the callback through a different activity/task.
    /** Writes and anything that must happen in order (ticks, deletes, retries). */
    static final java.util.concurrent.ExecutorService IO =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    /**
     * Reads that may run side by side (recap + list on open, a note's details), so one
     * slow request, e.g. a server waking up, no longer queues everything behind it.
     */
    static final java.util.concurrent.ExecutorService FETCH =
            java.util.concurrent.Executors.newCachedThreadPool();
    /** One token refresh at a time: Supabase rotates refresh tokens. */
    private static final Object SESSION_LOCK = new Object();
    private static final String AUTH = base(BuildConfig.SUPABASE_URL) + "/auth/v1";
    private static final String API = base(BuildConfig.API_URL);
    static final String WEB = base(BuildConfig.WEB_URL);
    private static final long TEN_MINUTES_MS = 10 * 60 * 1000;
    private final SecureStore store;
    private final Context context;

    ReelClient(Context context) {
        this.context = context.getApplicationContext();
        store = new SecureStore(context);
    }

    static boolean configured() {
        return secureBase(BuildConfig.SUPABASE_URL) && secureBase(API)
                && !BuildConfig.SUPABASE_KEY.trim().isEmpty();
    }

    boolean hasSession() {
        return store.read(SESSION) != null;
    }

    Uri newLogin(String sharedLink) throws Exception {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        String verifier = b64(bytes);
        String challenge = b64(MessageDigest.getInstance("SHA-256")
                .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        // If the browser didn't return and the user restarts from the launcher,
        // keep the previously selected link instead of overwriting it with null.
        String pendingLink = ShareLinks.extract(sharedLink);
        if (pendingLink == null) {
            try {
                String previous = store.read(PKCE);
                if (previous != null) {
                    JSONObject flow = new JSONObject(previous);
                    if (flow.getLong("until") >= System.currentTimeMillis()) {
                        pendingLink = ShareLinks.extract(flow.optString("link", null));
                    }
                }
            } catch (Exception ignored) { }
        }
        store.write(PKCE, new JSONObject().put("v", verifier)
                .put("until", System.currentTimeMillis() + TEN_MINUTES_MS)
                .put("link", pendingLink).toString());
        return Uri.parse(AUTH + "/authorize").buildUpon()
                .appendQueryParameter("provider", "google")
                .appendQueryParameter("redirect_to", REDIRECT)
                .appendQueryParameter("code_challenge", challenge)
                .appendQueryParameter("code_challenge_method", "s256")
                .build();
    }

    void completeLogin(Uri uri) throws Exception {
        if (!AuthReturn.isCallback(uri == null ? null : uri.toString())) {
            throw new IOException("Invalid sign-in callback.");
        }
        String code = AuthReturn.code(uri.toString());
        String pending = store.read(PKCE);
        if (pending == null && hasSession()) return; // Duplicate callback, already saved.
        if (pending == null || code == null) {
            throw new IOException("No matching sign-in. Please try again.");
        }
        JSONObject flow = new JSONObject(pending);
        if (flow.getLong("until") < System.currentTimeMillis()) {
            store.remove(PKCE);
            throw new IOException("Sign-in expired. Please try again.");
        }
        JSONObject session = token("pkce", new JSONObject().put("auth_code", code)
                .put("code_verifier", flow.getString("v")));
        VaultCache.clear(context); // possibly another account: never show its saves
        KeysActivity.remember(context, null);
        saveSession(session);
        try {
            String pendingLink = ShareLinks.extract(flow.optString("link", null));
            if (pendingLink != null) {
                store.write(RETURN_SHARE, new JSONObject().put("link", pendingLink)
                        .put("until", System.currentTimeMillis() + TEN_MINUTES_MS).toString());
            }
        } catch (Exception ignored) {
            // Sign-in is durable; an optional link handoff must not invalidate it.
        } finally {
            store.remove(PKCE);
        }
    }

    String returnShare() {
        synchronized (ReelClient.class) {
            String raw = store.read(RETURN_SHARE);
            if (raw == null) return null;
            try {
                JSONObject share = new JSONObject(raw);
                if (share.getLong("until") >= System.currentTimeMillis()) {
                    return ShareLinks.extract(share.optString("link", null));
                }
            } catch (Exception ignored) { }
            return null;
        }
    }

    void discardReturnShare(String link) {
        synchronized (ReelClient.class) {
            if (link != null && link.equals(returnShare())) store.remove(RETURN_SHARE);
        }
    }

    void setLoginOrigin(String origin) {
        try {
            store.write(LOGIN_ORIGIN, origin);
        } catch (Exception ignored) {
            // Falls back to the share popup, as before.
        }
    }

    String loginOrigin() {
        return store.read(LOGIN_ORIGIN);
    }

    void signOut() { // no instance lock: called while SESSION_LOCK is held
        store.remove(SESSION);
        store.remove(PKCE);
        store.remove(RETURN_SHARE);
        VaultCache.clear(context);
        KeysActivity.remember(context, null);
    }

    /** Queues a link. The receipt's "ai" says whether it will be processed: own | free | none. */
    synchronized JSONObject queue(String url) throws Exception {
        String access = currentAccessToken();
        String request = Uri.parse(API + "/process/url").buildUpon()
                .appendQueryParameter("url", url).toString();
        Response result = post(request, null, access, false);
        if (result.status == 401) {
            // A rejected auth request did not queue a note. Refresh once; never
            // repeat a submission with an unknown server outcome.
            result = post(request, null, accessTokenAfterReject(access), false);
        }
        if (result.status == 401) {
            signOut();
            throw new SignInRequired();
        }
        if (result.status >= 500) {
            throw new IOException("Server unavailable. Check the vault before sharing again.");
        }
        if (result.status < 200 || result.status >= 300) {
            throw new IOException("Server rejected this link (HTTP " + result.status + ").");
        }
        JSONObject queued = new JSONObject(result.body);
        if (queued.optString("note_id").isEmpty()) {
            throw new IOException("No queue receipt. Check the vault before sharing again.");
        }
        return queued;
    }

    // ── Bring your own AI key (docs/byok.md). Keys go up; only last4 ever comes back. ──

    JSONObject aiOverview() throws Exception {
        return new JSONObject(authorized("GET", API + "/account/ai", null).body);
    }

    JSONObject saveAiKey(String provider, String key) throws Exception {
        return new JSONObject(authorized("POST", API + "/account/ai/keys/" + Uri.encode(provider),
                new JSONObject().put("key", key)).body);
    }

    JSONObject deleteAiKey(String provider) throws Exception {
        return new JSONObject(authorized("DELETE", API + "/account/ai/keys/" + Uri.encode(provider), null).body);
    }

    /** "Since your last visit" summary for the home sheet. */
    JSONObject recap() throws Exception {
        return recap(true);
    }

    /** visit=true when the user just opened the app; refreshes pass false. */
    JSONObject recap(boolean visit) throws Exception {
        Response result = authorized("GET", API + "/memory/recap?visit=" + visit, null);
        return new JSONObject(result.body);
    }

    /** Every save, newest first, without transcripts (list rows only). */
    JSONArray notes() throws Exception {
        Response result = authorized("GET", API + "/notes/?compact=true", null);
        return new JSONObject(result.body).optJSONArray("notes");
    }

    JSONObject note(String noteId) throws Exception {
        return new JSONObject(authorized("GET", API + "/notes/" + Uri.encode(noteId), null).body);
    }

    synchronized void markOpened(String noteId) throws Exception {
        authorized("POST", API + "/notes/" + Uri.encode(noteId) + "/opened", null);
    }

    /** new | opened | done | archived */
    synchronized JSONObject setState(String noteId, String state) throws Exception {
        return new JSONObject(authorized("POST", API + "/notes/" + Uri.encode(noteId) + "/memory",
                new JSONObject().put("user_state", state)).body);
    }

    synchronized JSONObject setActionDone(String noteId, String actionId, boolean done) throws Exception {
        return new JSONObject(authorized("POST", API + "/notes/" + Uri.encode(noteId) + "/actions/"
                + Uri.encode(actionId), new JSONObject().put("done", done)).body);
    }

    synchronized JSONObject addAction(String noteId, String text) throws Exception {
        return new JSONObject(authorized("POST", API + "/notes/" + Uri.encode(noteId) + "/actions",
                new JSONObject().put("text", text)).body);
    }

    /** Delete a save everywhere: the note, its frames and every memory-layer trace. */
    synchronized void deleteNote(String noteId) throws Exception {
        authorized("DELETE", API + "/notes/" + Uri.encode(noteId), null);
    }

    synchronized void retry(String noteId) throws Exception {
        authorized("POST", API + "/notes/" + Uri.encode(noteId) + "/retry", null);
    }

    /** Tick off one to-do from the home sheet. */
    synchronized void completeAction(String noteId, String actionId) throws Exception {
        authorized("POST", API + "/notes/" + Uri.encode(noteId) + "/actions/" + Uri.encode(actionId),
                new JSONObject().put("done", true));
    }

    /** Wake the API while the user reads the share sheet, so Save is fast. Fire and forget. */
    static void warmUp() {
        if (!secureBase(API)) return;
        Thread ping = new Thread(() -> {
            try {
                HttpsURLConnection conn = (HttpsURLConnection) new URL(API + "/health").openConnection();
                conn.setConnectTimeout(15_000);
                conn.setReadTimeout(75_000);
                conn.getResponseCode();
                conn.disconnect();
            } catch (IOException ignored) {
                // Best effort only.
            }
        }, "reelsharing-warmup");
        ping.setDaemon(true);
        ping.start();
    }

    /** Idempotent authenticated call: refresh an expiring/rejected token once. */
    private Response authorized(String method, String url, JSONObject body) throws Exception {
        String access = currentAccessToken();
        Response result = send(method, url, body, access, false);
        if (result.status == 401) {
            result = send(method, url, body, accessTokenAfterReject(access), false);
        }
        if (result.status == 401) {
            signOut();
            throw new SignInRequired();
        }
        if (result.status < 200 || result.status >= 300) {
            throw new ApiError(result.status, result.body);
        }
        return result;
    }

    /** A token that is valid for at least 30 more seconds, refreshing it if needed. */
    private String currentAccessToken() throws Exception {
        synchronized (SESSION_LOCK) {
            JSONObject session = session();
            if (session.optLong("expires_at") <= System.currentTimeMillis() / 1000 + 30) {
                session = refresh(session);
            }
            return session.getString("access_token");
        }
    }

    /**
     * The server rejected {@code rejected}. Refresh, unless a parallel request already
     * did (then just use the newer token): refreshing twice with one refresh token
     * can make Supabase revoke the whole session.
     */
    private String accessTokenAfterReject(String rejected) throws Exception {
        synchronized (SESSION_LOCK) {
            JSONObject session = session();
            if (!rejected.equals(session.optString("access_token"))) return session.getString("access_token");
            return refresh(session).getString("access_token");
        }
    }

    private JSONObject session() throws Exception {
        String saved = store.read(SESSION);
        if (saved == null) throw new SignInRequired();
        return new JSONObject(saved);
    }

    private JSONObject refresh(JSONObject session) throws Exception {
        try {
            JSONObject next = token("refresh_token",
                    new JSONObject().put("refresh_token", session.getString("refresh_token")));
            saveSession(next);
            return next;
        } catch (AuthRejected e) {
            signOut();
            throw new SignInRequired();
        }
    }

    private void saveSession(JSONObject token) throws Exception {
        String access = token.getString("access_token");
        String refresh = token.getString("refresh_token");
        long expires = token.optLong("expires_at", 0);
        if (expires == 0) expires = System.currentTimeMillis() / 1000 + token.getLong("expires_in");
        store.write(SESSION, new JSONObject().put("access_token", access)
                .put("refresh_token", refresh).put("expires_at", expires).toString());
    }

    private JSONObject token(String grant, JSONObject payload) throws Exception {
        Response res = post(AUTH + "/token?grant_type=" + grant, payload, null, true);
        if (res.status == 400 || res.status == 401 || res.status == 403) throw new AuthRejected();
        if (res.status < 200 || res.status >= 300) {
            throw new IOException("Sign-in service unavailable (HTTP " + res.status + ").");
        }
        return new JSONObject(res.body);
    }

    private static Response post(String address, JSONObject payload, String bearer, boolean auth)
            throws IOException {
        return send("POST", address, payload, bearer, auth);
    }

    private static Response send(String method, String address, JSONObject payload, String bearer, boolean auth)
            throws IOException {
        HttpsURLConnection conn = (HttpsURLConnection) new URL(address).openConnection();
        try {
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(15_000);
            // Render's free tier can take ~45s to wake up; give it room.
            conn.setReadTimeout(75_000);
            conn.setRequestMethod(method);
            conn.setRequestProperty("Accept", "application/json");
            if (auth) conn.setRequestProperty("apikey", BuildConfig.SUPABASE_KEY);
            if (bearer != null) conn.setRequestProperty("Authorization", "Bearer " + bearer);
            if (payload != null) {
                byte[] data = payload.toString().getBytes(StandardCharsets.UTF_8);
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(data.length);
                try (OutputStream os = conn.getOutputStream()) { os.write(data); }
            }
            int status = conn.getResponseCode();
            String body = "";
            InputStream stream = status >= 200 && status < 300 ? conn.getInputStream()
                    : status >= 400 && status < 500 ? conn.getErrorStream() : null;
            if (stream != null) {
                try (InputStream in = stream) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buffer = new byte[4096];
                    for (int n; (n = in.read(buffer)) != -1; ) {
                        if (out.size() + n > 4_194_304) throw new IOException("Response too large");
                        out.write(buffer, 0, n);
                    }
                    body = new String(out.toByteArray(), StandardCharsets.UTF_8);
                }
            }
            return new Response(status, body);
        } finally {
            conn.disconnect();
        }
    }

    private static boolean secureBase(String value) {
        try {
            URL parsed = new URL(value);
            return "https".equals(parsed.getProtocol()) && !parsed.getHost().isEmpty()
                    && parsed.getUserInfo() == null && parsed.getQuery() == null && parsed.getRef() == null;
        } catch (Exception e) {
            return false;
        }
    }

    private static String base(String value) { return value.trim().replaceAll("/+$", ""); }

    private static String b64(byte[] data) {
        return Base64.encodeToString(data, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    private static final class Response {
        final int status;
        final String body;
        Response(int status, String body) { this.status = status; this.body = body; }
    }
    private static final class AuthRejected extends IOException {}

    /** A non-2xx answer. {@link #detail} is the server's sentence for the user, if it sent one. */
    static final class ApiError extends IOException {
        final int status;
        final String detail;

        ApiError(int status, String body) {
            super("ReelSharing API error (HTTP " + status + ").");
            this.status = status;
            String said = "";
            try {
                said = new JSONObject(body).optString("detail", "");
            } catch (Exception ignored) {
                // Not JSON: keep the generic message.
            }
            this.detail = said;
        }
    }
    static final class SignInRequired extends IOException {}
}
