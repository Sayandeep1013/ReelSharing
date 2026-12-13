package dev.reelsharing.share;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Chats on every device: sends what this phone changed (rename, pin, delete) and reads the account's
 * changes after the last cursor, a page at a time (the chat function's "sync", docs/ai-chat.md).
 * Safe to run twice: ops are idempotent on the server and rows merge by id here.
 */
final class ChatSync {
    private static final int PAGES = 25;   // 5,000 rows a run; the rest next time
    private static final Object LOCK = new Object();

    private ChatSync() {}

    /** Returns true when the chats here changed. Throws when the server can't be reached. */
    static boolean run(Context context, ReelClient client) throws Exception {
        synchronized (LOCK) {
            ChatStore store = new ChatStore(context);
            boolean changed = false;
            for (int page = 0; page < PAGES; page++) {
                JSONArray waiting = store.pendingOps(100);
                JSONArray ops = new JSONArray();
                long last = 0;
                for (int i = 0; i < waiting.length(); i++) {
                    JSONObject op = waiting.getJSONObject(i);
                    last = op.getLong("seq");
                    op.remove("seq");
                    ops.put(op);
                }
                String since = store.cursor();
                JSONObject body = new JSONObject().put("action", "sync").put("ops", ops)
                        .put("since", since == null ? JSONObject.NULL : since);
                JSONObject changes = client.chat(body);
                if (last > 0) store.sent(last);
                changed |= store.apply(changes);
                if (!changes.optBoolean("more") && store.pendingOps(1).length() == 0) break;
            }
            return changed;
        }
    }

    /** In the background, quietly: for screens that show chats. {@code after} runs on the main thread if anything changed. */
    static void soon(Context context, Runnable after) {
        Context app = context.getApplicationContext();
        ReelClient.FETCH.execute(() -> {
            try {
                ReelClient client = new ReelClient(app);
                if (!client.hasSession()) return;
                if (run(app, client) && after != null) new android.os.Handler(android.os.Looper.getMainLooper()).post(after);
            } catch (Exception e) {
                Log.w("ReelSharing", "Chats: not synced this time: " + e.getMessage());
            }
        });
    }
}
