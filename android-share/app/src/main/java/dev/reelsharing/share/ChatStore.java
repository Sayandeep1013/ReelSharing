package dev.reelsharing.share;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Chats on the phone, so they open at once and without a network. The server keeps them too;
 * this copy also knows what became of each answer's actions: a to-do the chat added is added
 * once, however often the answer arrives.
 */
final class ChatStore {
    static final String ASKING = "asking";
    static final String FAILED = "failed";

    private final Context context;
    private final VaultDb helper;

    ChatStore(Context context) {
        this.context = context.getApplicationContext();
        this.helper = VaultDb.get(context);
    }

    static final class Message {
        String id, chatId, role, state, text;
        long at;
        JSONObject data, applied;

        boolean mine() {
            return "user".equals(role);
        }
    }

    static final class Summary {
        String id, title;
        long at;
    }

    List<Message> messages(String chatId) {
        return read("chat_id = ?", chatId);
    }

    Message message(String id) {
        List<Message> rows = read("id = ?", id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private List<Message> read(String where, String value) {
        List<Message> out = new ArrayList<>();
        try (Cursor c = helper.getReadableDatabase().rawQuery(
                "SELECT id, chat_id, role, state, text, created_at, data, applied FROM chat WHERE " + where
                        + " ORDER BY created_at, role DESC", new String[]{value})) {
            while (c.moveToNext()) {
                Message m = new Message();
                m.id = c.getString(0);
                m.chatId = c.getString(1);
                m.role = c.getString(2);
                m.state = c.getString(3);
                m.text = c.getString(4);
                m.at = c.getLong(5);
                m.data = json(c.getString(6));
                m.applied = json(c.getString(7));
                out.add(m);
            }
        }
        return out;
    }

    /** Every chat on this phone, the last used first. Its title is its first question. */
    List<Summary> chats() {
        List<Summary> out = new ArrayList<>();
        try (Cursor c = helper.getReadableDatabase().rawQuery(
                "SELECT c.chat_id, MAX(c.created_at), (SELECT text FROM chat q WHERE q.chat_id = c.chat_id AND q.role = 'user'"
                        + " ORDER BY q.created_at LIMIT 1) FROM chat c GROUP BY c.chat_id ORDER BY 2 DESC", null)) {
            while (c.moveToNext()) {
                Summary s = new Summary();
                s.id = c.getString(0);
                s.at = c.getLong(1);
                s.title = c.isNull(2) ? "Chat" : c.getString(2);
                out.add(s);
            }
        }
        return out;
    }

    /** When each save was last used in an answer. */
    java.util.Map<String, Long> asked() {
        java.util.Map<String, Long> out = new java.util.HashMap<>();
        for (Message m : read("role = ?", "assistant")) {
            JSONArray saves = m.data.optJSONArray("saves");
            for (int i = 0; saves != null && i < saves.length(); i++) {
                JSONObject save = saves.optJSONObject(i);
                if (save != null) out.put(save.optString("id"), m.at);   // oldest first, so the last one stays
            }
        }
        return out;
    }

    void addQuestion(String id, String chatId, String text, JSONObject data) {
        ContentValues row = new ContentValues();
        row.put("id", id);
        row.put("chat_id", chatId);
        row.put("role", "user");
        row.put("created_at", System.currentTimeMillis());
        row.put("state", ASKING);
        row.put("text", text);
        row.put("data", data.toString());
        helper.getWritableDatabase().insertWithOnConflict("chat", null, row, SQLiteDatabase.CONFLICT_IGNORE);
    }

    /** {@code why}: what to show under a question that got no answer. */
    void setState(String id, String state, JSONObject why) {
        Message m = message(id);
        if (m == null) return;
        ContentValues row = new ContentValues();
        row.put("state", state);
        try {
            if (why == null) m.data.remove("why"); else m.data.put("why", why);
        } catch (JSONException ignored) { }
        row.put("data", m.data.toString());
        helper.getWritableDatabase().update("chat", row, "id = ?", new String[]{id});
    }

    /**
     * The answer to a question asked on this phone: stored, and its actions carried out, together
     * or not at all. If the app dies first, asking again returns the same answer and this runs then.
     */
    void answered(String questionId, JSONObject answer) {
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            Message question = message(questionId);
            // The chat was deleted, or the user signed out, while it was being answered.
            if (question == null) return;
            if (message(answer.optString("id")) == null) {
                JSONObject data = answer.optJSONObject("data");
                JSONArray actions = data == null ? null : data.optJSONArray("actions");
                JSONObject applied = new JSONObject();
                for (int i = 0; actions != null && i < actions.length(); i++) {
                    JSONObject action = actions.optJSONObject(i);
                    if (action == null) continue;
                    try {
                        applied.put(action.optString("id"), ChatActions.apply(Vault.get(context), action));
                    } catch (JSONException ignored) { }
                }
                // After its question even when the phone's clock runs ahead of the server's.
                insert(db, question.chatId, answer, Math.max(question.at + 1, System.currentTimeMillis()), applied);
            }
            setState(questionId, "", null);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        SyncJob.schedule(context);   // the job each change scheduled may have run before this was committed
    }

    private void insert(SQLiteDatabase db, String chatId, JSONObject message, long at, JSONObject applied) {
        ContentValues row = new ContentValues();
        row.put("id", message.optString("id"));
        row.put("chat_id", chatId);
        row.put("role", message.optString("role", "assistant"));
        row.put("created_at", at);
        row.put("text", message.optString("text"));
        JSONObject data = message.optJSONObject("data");
        row.put("data", data == null ? "{}" : data.toString());
        row.put("applied", applied.toString());
        db.insertWithOnConflict("chat", null, row, SQLiteDatabase.CONFLICT_IGNORE);
    }

    /** Messages from the server this phone doesn't have (a new phone). Their actions were done long ago. */
    boolean merge(String chatId, JSONArray messages) {
        boolean changed = false;
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            for (int i = 0; messages != null && i < messages.length(); i++) {
                JSONObject m = messages.optJSONObject(i);
                if (m == null || message(m.optString("id")) != null) continue;
                // An answer to a question this phone is still waiting for arrives through asking again.
                Message question = message(m.optString("reply_to"));
                if (question != null && !question.state.isEmpty()) continue;
                insert(db, chatId, m, Math.max(0, Times.parse(m.optString("created_at"))), new JSONObject());
                changed = true;
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return changed;
    }

    /** What became of one action: shown on its card, and used by Undo. */
    void setApplied(String messageId, String actionId, JSONObject outcome) {
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            Message m = message(messageId);
            if (m == null) return;
            m.applied.put(actionId, outcome);
            ContentValues row = new ContentValues();
            row.put("applied", m.applied.toString());
            db.update("chat", row, "id = ?", new String[]{messageId});
            db.setTransactionSuccessful();
        } catch (JSONException ignored) {
            // Never: both values are plain.
        } finally {
            db.endTransaction();
        }
    }

    void delete(String chatId) {
        helper.getWritableDatabase().delete("chat", "chat_id = ?", new String[]{chatId});
    }

    void clear() {
        helper.getWritableDatabase().delete("chat", null, null);
    }

    private static JSONObject json(String raw) {
        try {
            return new JSONObject(raw);
        } catch (JSONException e) {
            return new JSONObject();
        }
    }
}
