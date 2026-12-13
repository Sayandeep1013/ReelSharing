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
    private static final String CHAT = base(BuildConfig.SUPABASE_URL) + "/functions/v1/chat";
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
        Vault.get(context).clear(); // possibly another account: never show its saves
        Images.clear(context);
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

    /** Signed in with Google's sheet inside the app (GoogleSignIn): Google's id token becomes a session. */
    void completeGoogle(String idToken, String nonce) throws Exception {
        JSONObject session = token("id_token", new JSONObject().put("provider", "google")
                .put("id_token", idToken).put("nonce", nonce));
        Vault.get(context).clear(); // possibly another account: never show its saves
        Images.clear(context);
        KeysActivity.remember(context, null);
        saveSession(session);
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
        Vault.get(context).clear();
        Images.clear(context);
        SyncJob.cancelAll(context);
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

    // ── Sync (docs/local-first-sync.md) ──

    /** What changed since {@code cursor} (null: everything). visit=true also records a visit. */
    JSONObject changes(String cursor, boolean visit, int limit) throws Exception {
        Uri.Builder url = Uri.parse(API + "/sync/changes").buildUpon()
                .appendQueryParameter("visit", String.valueOf(visit))
                .appendQueryParameter("limit", String.valueOf(limit));
        if (cursor != null) url.appendQueryParameter("cursor", cursor);
        return new JSONObject(authorized("GET", url.toString(), null).body);
    }

    /** Upload changes made on the phone. Each has its own id, so sending twice is harmless. */
    JSONObject pushOps(JSONArray ops) throws Exception {
        return new JSONObject(authorized("POST", API + "/sync/ops", new JSONObject().put("ops", ops)).body);
    }

    // ── Collections (docs/collections.md) ──

    /** "Make a collection for my Goa trip": needs the user's own AI key (402 otherwise). */
    JSONObject collectionCommand(String text) throws Exception {
        return new JSONObject(authorized("POST", API + "/collections/command", new JSONObject().put("text", text)).body);
    }

    /** File every save that has no collection yet, in the background on the server. */
    JSONObject organizeCollections() throws Exception {
        return new JSONObject(authorized("POST", API + "/collections/organize", new JSONObject()).body);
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

    // ── Chat (docs/ai-chat.md): a Supabase function, so it never waits for Render to wake up ──

    /** One chat request other than a question. Throws ApiError with the server's sentence. */
    JSONObject chat(JSONObject body) throws Exception {
        String access = currentAccessToken();
        Response result = send("POST", CHAT, body, access, true);
        if (result.status == 401) result = send("POST", CHAT, body, accessTokenAfterReject(access), true);
        // Never signs out: a refusal here must not empty the vault on the phone.
        if (result.status < 200 || result.status >= 300) throw new ApiError(result.status, result.body);
        return new JSONObject(result.body);
    }

    /** Gets each event of an answer as it is written, on the calling thread. */
    interface Events {
        void on(JSONObject event);
    }

    /** Ask a question and read the answer as it comes. Returns when the server is done or the line drops. */
    void ask(JSONObject body, Events events) throws Exception {
        String access = currentAccessToken();
        try {
            stream(body, access, events);
        } catch (ApiError e) {
            if (e.status != 401) throw e;
            stream(body, accessTokenAfterReject(access), events);
        }
    }

    private static void stream(JSONObject body, String access, Events events) throws IOException {
        HttpsURLConnection conn = (HttpsURLConnection) new URL(CHAT).openConnection();
        try {
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(8_000);
            conn.setReadTimeout(20_000);   // the server says it's there every 5 s, so silence means a dead line
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Accept", "text/event-stream");
            conn.setRequestProperty("apikey", BuildConfig.SUPABASE_KEY);
            conn.setRequestProperty("Authorization", "Bearer " + access);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setDoOutput(true);
            byte[] data = body.toString().getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(data.length);
            try (OutputStream os = conn.getOutputStream()) { os.write(data); }
            int status = conn.getResponseCode();
            if (status != 200) {
                InputStream error = conn.getErrorStream();
                throw new ApiError(status, error == null ? "" : text(error));
            }
            try (java.io.BufferedReader in = new java.io.BufferedReader(
                    new java.io.InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = in.readLine()) != null; ) {
                    JSONObject event = ChatText.event(line);
                    if (event != null) events.on(event);
                }
            }
        } finally {
            conn.disconnect();
        }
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
                body = text(stream);
            }
            return new Response(status, body);
        } finally {
            conn.disconnect();
        }
    }

    private static String text(InputStream stream) throws IOException {
        try (InputStream in = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            for (int n; (n = in.read(buffer)) != -1; ) {
                if (out.size() + n > 4_194_304) throw new IOException("Response too large");
                out.write(buffer, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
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
    static final class AuthRejected extends IOException {}

    /** A non-2xx answer. {@link #detail} is the server's sentence for the user, if it sent one. */
    static final class ApiError extends IOException {
        final int status;
        final String detail;
        final String code;   // the chat's word for it: busy, daily, full…

        ApiError(int status, String body) {
            super("ReelSharing API error (HTTP " + status + ").");
            this.status = status;
            String said = "";
            String word = "";
            try {
                JSONObject answer = new JSONObject(body);
                said = answer.optString("detail", "");
                JSONObject error = answer.optJSONObject("error");
                if (error != null) {
                    said = error.optString("message", said);
                    word = error.optString("code", "");
                }
            } catch (Exception ignored) {
                // Not JSON: keep the generic message.
            }
            this.detail = said;
            this.code = word;
        }
    }
    static final class SignInRequired extends IOException {}
}
