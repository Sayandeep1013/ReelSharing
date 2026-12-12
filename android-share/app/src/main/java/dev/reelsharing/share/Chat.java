package dev.reelsharing.share;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONException;
import org.json.JSONObject;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Asking a question (docs/ai-chat.md). The work belongs to the app, not to a screen: leaving the
 * chat doesn't stop an answer. A question keeps its id, so after a dropped connection or a killed
 * app it is simply asked again, and the server hands back the answer it already wrote.
 */
final class Chat {
    private static final String PREFS = "chat";
    private static final long GIVE_UP_MS = 150_000;    // the server stops at 100 s
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean PREPARING = new AtomicBoolean();

    /** The question being answered now. Read it on the main thread only. */
    static final class Live {
        final String questionId, chatId;
        String status = "Thinking…";
        final StringBuilder text = new StringBuilder();

        Live(String questionId, String chatId) {
            this.questionId = questionId;
            this.chatId = chatId;
        }
    }

    interface Listener {
        /** New words or a new status; {@code finished}: the answer (or a failure) is in the store. */
        void onChat(String chatId, boolean finished);
    }

    static Live live;             // main thread only
    private static Listener listener;

    private Chat() {}

    static void listen(Listener value) {
        listener = value;
    }

    static void unlisten(Listener value) {
        if (listener == value) listener = null;
    }

    /** A new question. {@code choice}: a model for this question only, or null. */
    static void ask(Context context, String chatId, String text, String noteId, String choice) {
        if (live != null) return;   // one at a time; the screen's button is off meanwhile
        String id = UUID.randomUUID().toString();
        JSONObject data = new JSONObject();
        try {
            if (noteId != null) data.put("note_id", noteId);
            if (choice != null) data.put("choice", choice);
        } catch (JSONException ignored) { }
        new ChatStore(context).addQuestion(id, chatId, text, data);
        resume(context, id);
    }

    /** Ask a stored question (again): after a failure, or because the app was closed before its answer came. */
    static void resume(Context context, String questionId) {
        if (live != null) return;
        Context app = context.getApplicationContext();
        ChatStore store = new ChatStore(app);
        ChatStore.Message question = store.message(questionId);
        if (question == null) return;
        store.setState(questionId, ChatStore.ASKING, null);
        Live now = new Live(questionId, question.chatId);
        live = now;
        tell(now, false);
        ReelClient.FETCH.execute(() -> {
            JSONObject why = null;
            try {
                why = run(app, store, question, now);
            } catch (RuntimeException e) {
                android.util.Log.e("ReelSharing", "Chat failed", e);
                why = why("failed", "Something went wrong. Try again.", null);
            }
            if (why != null) store.setState(questionId, ChatStore.FAILED, why);
            MAIN.post(() -> {
                live = null;
                tell(now, true);
            });
        });
    }

    /** Returns null once the answer is stored, or why there is none. */
    private static JSONObject run(Context app, ChatStore store, ChatStore.Message question, Live now) {
        ReelClient client = new ReelClient(app);
        Vault vault = Vault.get(app);
        long until = System.currentTimeMillis() + GIVE_UP_MS;
        JSONObject[] end = new JSONObject[1];
        int silent = 0;
        while (true) {
            try {
                JSONObject body = new JSONObject().put("action", "ask").put("id", question.id).put("chat_id", question.chatId)
                        .put("text", question.text).put("pending", vault.pendingOps(200)).put("zone", TimeZone.getDefault().getID());
                if (question.data.has("note_id")) body.put("note_id", question.data.optString("note_id"));
                if (question.data.has("choice")) body.put("choice", question.data.optString("choice"));
                client.ask(body, event -> {
                    switch (event.optString("type")) {
                        case "done":
                        case "error":
                            end[0] = event;
                            break;
                        default:
                            MAIN.post(() -> show(now, event));
                    }
                });
                if (end[0] != null) {
                    if ("error".equals(end[0].optString("type"))) {
                        return why(end[0].optString("code"), end[0].optString("message"),
                                end[0].isNull("retry_at") ? null : end[0].optString("retry_at"));
                    }
                    JSONObject answer = end[0].optJSONObject("message");
                    if (answer == null) return why("failed", "Something went wrong. Try again.", null);
                    store.answered(question.id, answer);
                    return null;
                }
                // The line dropped halfway. The server goes on writing: ask again for what it wrote.
            } catch (ReelClient.SignInRequired e) {
                return why("signin", "Sign in again to use the chat.", null);
            } catch (ReelClient.ApiError e) {
                if (!"busy".equals(e.code) && e.status < 500) {
                    if (e.status == 404) return why("off", "The chat isn't switched on yet. Try again later.", null);
                    return why(e.code.isEmpty() ? "failed" : e.code,
                            e.detail.isEmpty() ? "The chat didn't accept that (HTTP " + e.status + ")." : e.detail, null);
                }
            } catch (UnknownHostException | ConnectException e) {
                return why("offline", "You're offline. The chat needs the internet.", null);
            } catch (SocketTimeoutException e) {
                // Connected, but nothing gets through: the first may be an old connection, the second isn't.
                if (++silent == 2) return why("offline", "Your internet isn't responding. The chat needs it.", null);
            } catch (Exception e) {
                android.util.Log.w("ReelSharing", "Chat: connection lost, asking again: " + e.getMessage());
            }
            if (System.currentTimeMillis() > until) {
                return why("failed", "The answer didn't come through. Try again.", null);
            }
            MAIN.post(() -> {
                now.status = "Reconnecting…";
                now.text.setLength(0);
                tell(now, false);
            });
            try {
                Thread.sleep(3000);
            } catch (InterruptedException e) {
                return why("failed", "Stopped.", null);
            }
        }
    }

    private static void show(Live now, JSONObject event) {
        switch (event.optString("type")) {
            case "status":
                now.status = event.optString("text");
                break;
            case "text":
                now.text.append(event.optString("delta"));
                break;
            case "reset":
                now.text.setLength(0);
                break;
            default:
                return;
        }
        tell(now, false);
    }

    private static void tell(Live now, boolean finished) {
        if (listener != null) listener.onChat(now.chatId, finished);
    }

    private static JSONObject why(String code, String message, String retryAt) {
        try {
            return new JSONObject().put("code", code).put("message", message).put("retry_at", retryAt);
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    // ── Settings, kept on the phone so the model names are there at once ──

    static JSONObject settings(Context context) {
        String saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("settings", null);
        try {
            return saved == null ? null : new JSONObject(saved);
        } catch (JSONException e) {
            return null;
        }
    }

    static void rememberSettings(Context context, JSONObject value) {
        SharedPreferences.Editor prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        if (value == null) prefs.remove("settings"); else prefs.putString("settings", value.toString());
        prefs.apply();
    }

    /**
     * Search by meaning needs a little work on the server for each new save. It does a few per
     * call, so ask until none are left. Quiet: without it, search still finds words.
     */
    static void prepare(Context context) {
        if (!PREPARING.compareAndSet(false, true)) return;
        ReelClient client = new ReelClient(context);
        if (!client.hasSession()) {
            PREPARING.set(false);
            return;
        }
        ReelClient.FETCH.execute(() -> {
            try {
                for (int i = 0; i < 60; i++) {
                    if (client.chat(new JSONObject().put("action", "prepare")).optInt("left") <= 0) break;
                }
            } catch (Exception e) {
                android.util.Log.w("ReelSharing", "Chat: couldn't prepare search: " + e.getMessage());
            } finally {
                PREPARING.set(false);
            }
        });
    }
}
