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
        boolean pinned;
        /** The start of the last answer, for the list of chats. */
        String last = "";
        /** The first save the chat's answers were about, for its cover in lists; null when none. */
        String noteId;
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

    /** Every chat, the last used first. Its title is the one it was given, else its first question. */
    List<Summary> chats() {
        java.util.Map<String, Summary> all = new java.util.LinkedHashMap<>();
        SQLiteDatabase db = helper.getReadableDatabase();
        try (Cursor c = db.rawQuery(
                "SELECT c.chat_id, MAX(c.created_at),"
                        + " (SELECT text FROM chat q WHERE q.chat_id = c.chat_id AND q.role = 'user' ORDER BY q.created_at LIMIT 1),"
                        + " (SELECT text FROM chat a WHERE a.chat_id = c.chat_id AND a.role = 'assistant' ORDER BY a.created_at DESC LIMIT 1),"
                        + " (SELECT data FROM chat d WHERE d.chat_id = c.chat_id AND d.role = 'assistant' AND d.data LIKE '%\"saves\"%'"
                        + " ORDER BY d.created_at LIMIT 1)"
                        + " FROM chat c GROUP BY c.chat_id", null)) {
            while (c.moveToNext()) {
                Summary s = new Summary();
                s.id = c.getString(0);
                s.at = c.getLong(1);
                s.title = c.isNull(2) ? "Chat" : c.getString(2);
                s.last = c.isNull(3) ? "" : c.getString(3);
                s.noteId = firstSave(c.isNull(4) ? null : c.getString(4));
                all.put(s.id, s);
            }
        }
        try (Cursor c = db.rawQuery("SELECT id, title, pinned, deleted, updated_at FROM chats", null)) {
            while (c.moveToNext()) {
                String id = c.getString(0);
                if (c.getInt(3) != 0) {
                    all.remove(id);
                    continue;
                }
                Summary s = all.get(id);
                if (s == null) continue;   // a chat with no messages here yet shows once they arrive
                if (!c.getString(1).isEmpty()) s.title = c.getString(1);
                s.pinned = c.getInt(2) != 0;
            }
        }
        List<Summary> out = new ArrayList<>(all.values());
        java.util.Collections.sort(out, (a, b) -> Long.compare(b.at, a.at));
        return out;
    }

    private static String firstSave(String data) {
        if (data == null) return null;
        try {
            JSONArray saves = new JSONObject(data).optJSONArray("saves");
            JSONObject first = saves == null ? null : saves.optJSONObject(0);
            String id = first == null ? "" : first.optString("id");
            return id.isEmpty() ? null : id;
        } catch (org.json.JSONException e) {
            return null;
        }
    }

    /** Chats with a question or answer containing every word, the last used first. */
    List<Summary> search(String words) {
        String[] parts = words.trim().toLowerCase(java.util.Locale.ROOT).split("\\s+");
        java.util.Set<String> hit = null;
        for (String part : parts) {
            if (part.isEmpty()) continue;
            java.util.Set<String> ids = new java.util.HashSet<>();
            String like = "%" + part.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            try (Cursor c = helper.getReadableDatabase().rawQuery(
                    "SELECT DISTINCT chat_id FROM chat WHERE lower(text) LIKE ? ESCAPE '\\'",
                    new String[]{like})) {
                while (c.moveToNext()) ids.add(c.getString(0));
            }
            try (Cursor c = helper.getReadableDatabase().rawQuery(
                    "SELECT id FROM chats WHERE deleted = 0 AND lower(title) LIKE ? ESCAPE '\\'", new String[]{like})) {
                while (c.moveToNext()) ids.add(c.getString(0));
            }
            if (hit == null) hit = ids; else hit.retainAll(ids);
        }
        List<Summary> out = new ArrayList<>();
        for (Summary s : chats()) if (hit == null || hit.contains(s.id)) out.add(s);
        return out;
    }

    // ── Changes made here, for every device (ChatSync) ────────────────────

    void rename(String chatId, String title) {
        String clean = title.trim().replaceAll("\\s+", " ");
        if (clean.length() > 120) clean = clean.substring(0, 120);
        if (clean.isEmpty()) return;
        upsert(chatId, "title", clean);
        queue("rename", chatId, clean, null);
    }

    void pin(String chatId, boolean pinned) {
        upsert(chatId, "pinned", pinned ? 1 : 0);
        queue("pin", chatId, null, pinned);
    }

    /** Gone from every device: the messages here at once, the account's at the next sync. */
    void delete(String chatId) {
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("chat", "chat_id = ?", new String[]{chatId});
            upsert(chatId, "deleted", 1);
            queue("delete", chatId, null, null);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private void upsert(String chatId, String column, Object value) {
        SQLiteDatabase db = helper.getWritableDatabase();
        ContentValues row = new ContentValues();
        row.put("id", chatId);
        db.insertWithOnConflict("chats", null, row, SQLiteDatabase.CONFLICT_IGNORE);
        ContentValues change = new ContentValues();
        if (value instanceof Integer) change.put(column, (Integer) value); else change.put(column, String.valueOf(value));
        db.update("chats", change, "id = ?", new String[]{chatId});
    }

    private void queue(String type, String chatId, String title, Boolean pinned) {
        ContentValues op = new ContentValues();
        op.put("op_id", java.util.UUID.randomUUID().toString());
        op.put("type", type);
        op.put("chat_id", chatId);
        if (title != null) op.put("title", title);
        if (pinned != null) op.put("pinned", pinned ? 1 : 0);
        helper.getWritableDatabase().insert("chat_ops", null, op);
    }

    /** What waits to be sent, oldest first: {seq, id, type, chat_id, title?, pinned?}. */
    JSONArray pendingOps(int limit) {
        JSONArray out = new JSONArray();
        try (Cursor c = helper.getReadableDatabase().rawQuery(
                "SELECT seq, op_id, type, chat_id, title, pinned FROM chat_ops ORDER BY seq LIMIT " + limit, null)) {
            while (c.moveToNext()) {
                JSONObject op = new JSONObject();
                try {
                    op.put("seq", c.getLong(0)).put("id", c.getString(1)).put("type", c.getString(2)).put("chat_id", c.getString(3));
                    if (!c.isNull(4)) op.put("title", c.getString(4));
                    if (!c.isNull(5)) op.put("pinned", c.getInt(5) != 0);
                } catch (JSONException ignored) {
                    // Never: plain values.
                }
                out.put(op);
            }
        }
        return out;
    }

    void sent(long upToSeq) {
        helper.getWritableDatabase().delete("chat_ops", "seq <= ?", new String[]{String.valueOf(upToSeq)});
    }

    String cursor() {
        try (Cursor c = helper.getReadableDatabase().rawQuery("SELECT value FROM meta WHERE key = 'chat_cursor'", null)) {
            return c.moveToFirst() ? c.getString(0) : null;
        }
    }

    /**
     * One page of the account's changes: chats (title, pinned, deleted) and messages this phone hasn't got.
     * Returns true when anything here changed. A chat changed here and not sent yet keeps its own values.
     */
    boolean apply(JSONObject changes) {
        boolean changed = false;
        java.util.Set<String> waiting = new java.util.HashSet<>();
        JSONArray ops = pendingOps(500);
        for (int i = 0; i < ops.length(); i++) waiting.add(ops.optJSONObject(i).optString("chat_id"));
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            JSONArray chats = changes.optJSONArray("chats");
            for (int i = 0; chats != null && i < chats.length(); i++) {
                JSONObject c = chats.optJSONObject(i);
                String id = c == null ? "" : c.optString("id");
                if (id.isEmpty() || waiting.contains(id)) continue;
                ContentValues row = new ContentValues();
                row.put("id", id);
                row.put("title", c.optString("title", ""));
                row.put("pinned", c.optBoolean("pinned") ? 1 : 0);
                row.put("deleted", c.optBoolean("deleted") ? 1 : 0);
                row.put("updated_at", Math.max(0, Times.parse(c.optString("updated_at"))));
                db.insertWithOnConflict("chats", null, row, SQLiteDatabase.CONFLICT_REPLACE);
                if (c.optBoolean("deleted")) db.delete("chat", "chat_id = ?", new String[]{id});
                changed = true;
            }
            JSONArray messages = changes.optJSONArray("messages");
            for (int i = 0; messages != null && i < messages.length(); i++) {
                JSONObject m = messages.optJSONObject(i);
                if (m == null || m.optString("id").isEmpty() || message(m.optString("id")) != null) continue;
                String chatId = m.optString("chat_id");
                if (deleted(chatId)) continue;
                Message question = message(m.optString("reply_to"));
                if (question != null && !question.state.isEmpty()) continue;   // its own answer is on the way
                insert(db, chatId, m, Math.max(0, Times.parse(m.optString("created_at"))), new JSONObject());
                changed = true;
            }
            String next = changes.optString("cursor", "");
            if (!next.isEmpty()) {
                ContentValues meta = new ContentValues();
                meta.put("key", "chat_cursor");
                meta.put("value", next);
                db.insertWithOnConflict("meta", null, meta, SQLiteDatabase.CONFLICT_REPLACE);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return changed;
    }

    private boolean deleted(String chatId) {
        try (Cursor c = helper.getReadableDatabase().rawQuery("SELECT deleted FROM chats WHERE id = ?", new String[]{chatId})) {
            return c.moveToFirst() && c.getInt(0) != 0;
        }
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
        // Asking in a chat deleted on another device brings it back, here as on the server.
        ContentValues alive = new ContentValues();
        alive.put("deleted", 0);
        helper.getWritableDatabase().update("chats", alive, "id = ?", new String[]{chatId});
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
