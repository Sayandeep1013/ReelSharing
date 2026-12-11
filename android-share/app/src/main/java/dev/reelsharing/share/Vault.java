package dev.reelsharing.share;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * The vault, local-first (docs/local-first-sync.md).
 *
 * Reads come from SQLite and never wait for the network. A change is applied to the
 * local row and written to the outbox in one transaction, then uploaded by
 * {@link #sync}. Rows pulled from the server get the still-waiting changes applied on
 * top again (rebase), so what you did stays on screen until the server has it.
 */
final class Vault {
    private static final String TAG = "ReelSharing";
    private static final int PUSH_BATCH = 50;
    private static final int PULL_PAGE = 200;
    private static final long SESSION_GAP = 30 * 60 * 1000L;   // same rule as the server's visits
    private static final int MAX_ACTIONS = 12;
    private static final Object SYNC = new Object();
    private static Vault instance;

    private final Context context;
    private final VaultDb helper;

    static synchronized Vault get(Context context) {
        if (instance == null) {
            instance = new Vault(context.getApplicationContext());
            // 0.4.x kept a JSON copy of the vault in files. Move it into the database so the
            // first open after updating is instant too, then drop the files.
            File legacy = new File(context.getApplicationContext().getFilesDir(), "vault-cache");
            if (legacy.exists()) {
                instance.importLegacy(legacy);
                deleteTree(legacy);
            }
        }
        return instance;
    }

    private Vault(Context context) {
        this.context = context;
        this.helper = VaultDb.get(context);
    }

    /**
     * Seed an empty vault from the files 0.4.x left behind: the list rows, replaced by the
     * full copy of a save where one was kept. No cursor is stored, so the first sync is
     * still a full download that replaces every row.
     */
    private void importLegacy(File dir) {
        if (ready()) return;
        try {
            String raw = readFile(new File(dir, "vault.json"));
            JSONArray rows = raw == null ? null : new JSONObject(raw).optJSONArray("notes");
            if (rows == null || rows.length() == 0) return;
            SQLiteDatabase db = helper.getWritableDatabase();
            db.beginTransaction();
            try {
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = rows.optJSONObject(i);
                    String id = row == null ? "" : row.optString("id");
                    if (!id.matches("[A-Za-z0-9-]{1,64}")) continue;
                    String full = readFile(new File(new File(dir, "notes"), id + ".json"));
                    store(db, full != null ? new JSONObject(full) : row);
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        } catch (Exception e) {
            Log.w(TAG, "Couldn't import the old vault copy; the first sync downloads it", e);
        }
    }

    private static String readFile(File file) {
        if (!file.isFile()) return null;
        try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[16384];
            for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
            return out.toString("UTF-8");
        } catch (java.io.IOException e) {
            return null;
        }
    }

    // ── Reads ─────────────────────────────────────────────────────────────

    /** Every save, newest first. */
    JSONArray notes() {
        return query("SELECT json FROM notes ORDER BY created_at DESC", null);
    }

    /** Saves whose words contain every word of {@code text} (title, summary, tags, to-dos…). */
    JSONArray search(String text) {
        String[] words = text.toLowerCase(Locale.ROOT).trim().split("\\s+");
        StringBuilder where = new StringBuilder();
        List<String> args = new ArrayList<>();
        for (String word : words) {
            if (word.isEmpty()) continue;
            where.append(where.length() == 0 ? " WHERE" : " AND").append(" search LIKE ? ESCAPE '\\'");
            args.add("%" + word.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        }
        return query("SELECT json FROM notes" + where + " ORDER BY created_at DESC", args.toArray(new String[0]));
    }

    JSONObject note(String id) {
        JSONArray rows = query("SELECT json FROM notes WHERE id = ?", new String[]{id});
        return rows.length() == 0 ? null : rows.optJSONObject(0);
    }

    /** True once the vault has been downloaded at least once on this phone. */
    boolean ready() {
        return meta("cursor") != null || pending() > 0 || count() > 0;
    }

    /** When the last complete sync finished (epoch ms), or 0. */
    long syncedAt() {
        String value = meta("synced_at");
        return value == null ? 0 : Long.parseLong(value);
    }

    int pending() {
        return (int) android.database.DatabaseUtils.queryNumEntries(helper.getReadableDatabase(), "outbox");
    }

    private int count() {
        return (int) android.database.DatabaseUtils.queryNumEntries(helper.getReadableDatabase(), "notes");
    }

    /** The home summary, built from the local rows. */
    JSONObject recap() {
        return Recap.build(notes(), since(), System.currentTimeMillis());
    }

    // ── Visit memory ("since your last visit") ────────────────────────────

    /** The app was opened: start or continue a visit. Activity 30 min apart is a new visit. */
    void visit() {
        long now = System.currentTimeMillis();
        long last = longMeta("last_seen");
        long previous = longMeta("previous_visit");
        if (last >= 0 && now - last > SESSION_GAP) previous = last;
        putMeta("previous_visit", previous < 0 ? null : String.valueOf(previous));
        putMeta("last_seen", String.valueOf(now));
    }

    long since() {
        return longMeta("previous_visit");
    }

    // ── Local changes (instant; uploaded by sync) ─────────────────────────

    void opened(String noteId) {
        change("opened", noteId, new JSONObject());
    }

    void setState(String noteId, String state) {
        change("state", noteId, put(new JSONObject(), "user_state", state));
    }

    void setActionDone(String noteId, String actionId, boolean done) {
        change("action_done", noteId, put(put(new JSONObject(), "action_id", actionId), "done", done));
    }

    /** Returns false when the save already has its maximum of open to-dos. */
    boolean addAction(String noteId, String text) {
        JSONObject note = note(noteId);
        if (note != null && openActions(note) >= MAX_ACTIONS && !hasDone(note)) return false;
        String clean = text.trim().replaceAll("\\s+", " ");
        if (clean.length() > 140) clean = clean.substring(0, 140);
        change("action_add", noteId, put(put(new JSONObject(), "action_id", UUID.randomUUID().toString()), "text", clean));
        return true;
    }

    void deleteAction(String noteId, String actionId) {
        change("action_delete", noteId, put(new JSONObject(), "action_id", actionId));
    }

    void delete(String noteId) {
        change("delete", noteId, new JSONObject());
    }

    void retry(String noteId) {
        change("retry", noteId, new JSONObject());
    }

    private void change(String type, String noteId, JSONObject args) {
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            JSONObject note = note(noteId);
            if (note != null) {
                JSONObject next = apply(note, type, args);
                if (next == null) db.delete("notes", "id = ?", new String[]{noteId});
                else store(db, next);
            }
            ContentValues op = new ContentValues();
            op.put("op_id", UUID.randomUUID().toString());
            op.put("type", type);
            op.put("note_id", noteId);
            op.put("args", args.toString());
            op.put("at", Times.iso(System.currentTimeMillis()));
            db.insertOrThrow("outbox", null, op);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        SyncJob.schedule(context);
    }

    /**
     * One change applied to a row, exactly as the server applies it (routes/notes.py).
     * Returns null when the change removes the save.
     */
    static JSONObject apply(JSONObject note, String type, JSONObject args) {
        try {
            String now = Times.iso(System.currentTimeMillis());
            switch (type) {
                case "opened":
                    note.put("open_count", note.optInt("open_count") + 1).put("last_opened_at", now);
                    if ("new".equals(note.optString("user_state")) && "done".equals(note.optString("status"))) {
                        note.put("user_state", "opened");
                    }
                    return note;
                case "state":
                    return note.put("user_state", args.optString("user_state"));
                case "action_done": {
                    JSONArray actions = note.optJSONArray("next_actions");
                    JSONObject target = find(actions, args.optString("action_id"));
                    if (target == null) return note;
                    boolean done = args.optBoolean("done");
                    boolean was = target.optBoolean("done");
                    target.put("done", done);
                    String state = note.optString("user_state");
                    if (done && !was && !"archived".equals(state) && allDone(actions)) note.put("user_state", "done");
                    else if (!done && was && "done".equals(state)) note.put("user_state", "opened");
                    return note;
                }
                case "action_add": {
                    JSONArray actions = note.optJSONArray("next_actions");
                    if (actions == null) {
                        actions = new JSONArray();
                        note.put("next_actions", actions);
                    }
                    String id = args.optString("action_id");
                    if (find(actions, id) != null) return note;
                    if (actions.length() >= MAX_ACTIONS) {
                        for (int i = 0; i < actions.length(); i++) {
                            JSONObject a = actions.optJSONObject(i);
                            if (a != null && a.optBoolean("done")) {
                                actions.remove(i);
                                break;
                            }
                        }
                    }
                    actions.put(new JSONObject().put("id", id).put("text", args.optString("text"))
                            .put("done", false).put("source", "user"));
                    return note;
                }
                case "action_delete": {
                    JSONArray actions = note.optJSONArray("next_actions");
                    JSONArray kept = new JSONArray();
                    for (int i = 0; actions != null && i < actions.length(); i++) {
                        JSONObject a = actions.optJSONObject(i);
                        if (a == null || !args.optString("action_id").equals(a.optString("id"))) kept.put(actions.opt(i));
                    }
                    return note.put("next_actions", kept);
                }
                case "delete":
                    return null;
                case "retry":
                    if (!"failed".equals(note.optString("status"))) return note;
                    return note.put("status", "pending").put("status_message", "Queued for retry...")
                            .put("error_message", JSONObject.NULL).put("error_code", JSONObject.NULL);
                default:
                    return note;
            }
        } catch (JSONException e) {
            return note;
        }
    }

    // ── Sync ──────────────────────────────────────────────────────────────

    /** Upload waiting changes, then download what changed. Throws when the server can't be reached. */
    void sync(ReelClient client, boolean visit) throws Exception {
        synchronized (SYNC) {
            push(client);
            pull(client, visit);
        }
    }

    /** Upload only (SyncJob when there is nothing to show yet). */
    void push(ReelClient client) throws Exception {
        synchronized (SYNC) {
            while (true) {
                List<String[]> batch = waiting(PUSH_BATCH);
                if (batch.isEmpty()) return;
                JSONArray ops = new JSONArray();
                for (String[] op : batch) {
                    ops.put(new JSONObject().put("id", op[0]).put("type", op[1]).put("note_id", op[2])
                            .put("args", new JSONObject(op[3])).put("at", op[4]));
                }
                JSONObject answer;
                try {
                    answer = client.pushOps(ops);
                } catch (ReelClient.ApiError e) {
                    if (e.status >= 400 && e.status < 500 && e.status != 401 && e.status != 403
                            && e.status != 408 && e.status != 429) {
                        // The server will never take this batch (malformed): drop it rather than
                        // block every later change. The next pull shows the server's truth.
                        Log.e(TAG, "Sync: server refused a batch (HTTP " + e.status + "), dropping it");
                        for (String[] op : batch) forgetOp(op[0]);
                        continue;
                    }
                    throw e;
                }
                JSONArray results = answer.optJSONArray("results");
                for (int i = 0; results != null && i < results.length(); i++) {
                    JSONObject result = results.optJSONObject(i);
                    if (result == null) continue;
                    String outcome = result.optString("outcome");
                    if ("gone".equals(outcome) || "rejected".equals(outcome)) {
                        Log.w(TAG, "Sync: change " + outcome + ": " + result.optString("detail"));
                    }
                    forgetOp(result.optString("id"));
                }
                JSONArray rows = answer.optJSONArray("notes");
                SQLiteDatabase db = helper.getWritableDatabase();
                for (int i = 0; rows != null && i < rows.length(); i++) {
                    JSONObject row = rows.optJSONObject(i);
                    if (row != null) storeServerRow(db, row);
                }
                if (results == null || results.length() == 0) return;  // nothing confirmed: don't spin
            }
        }
    }

    private void pull(ReelClient client, boolean visit) throws Exception {
        String cursor = meta("cursor");
        boolean first = true;
        while (true) {
            JSONObject page = client.changes(cursor, visit && first, PULL_PAGE);
            SQLiteDatabase db = helper.getWritableDatabase();
            db.beginTransaction();
            try {
                if (first) {
                    JSONArray deleted = page.optJSONArray("deleted");
                    for (int i = 0; deleted != null && i < deleted.length(); i++) {
                        String id = deleted.optString(i);
                        db.delete("notes", "id = ?", new String[]{id});
                        db.delete("outbox", "note_id = ?", new String[]{id});
                    }
                    adoptServerVisit(page.optJSONObject("memory"));
                }
                JSONArray rows = page.optJSONArray("notes");
                for (int i = 0; rows != null && i < rows.length(); i++) {
                    JSONObject row = rows.optJSONObject(i);
                    if (row != null) storeServerRow(db, row);
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
            cursor = page.optString("cursor", cursor);
            first = false;
            if (!page.optBoolean("more")) break;
        }
        putMeta("cursor", cursor);
        putMeta("synced_at", String.valueOf(System.currentTimeMillis()));
    }

    /** A fresh install still knows your last visit from the server (and so from the website). */
    private void adoptServerVisit(JSONObject memory) {
        if (memory == null || meta("visit_seeded") != null) return;
        long previous = Times.parse(memory.optString("previous_visit_at", null));
        if (previous >= 0 && since() < 0) putMeta("previous_visit", String.valueOf(previous));
        putMeta("visit_seeded", "1");
    }

    /** The server's row, with the changes still waiting in the outbox applied on top. */
    private void storeServerRow(SQLiteDatabase db, JSONObject row) {
        String id = row.optString("id");
        if (id.isEmpty()) return;
        JSONObject note = row;
        for (String[] op : waitingFor(id)) {
            try {
                note = apply(note, op[1], new JSONObject(op[3]));
            } catch (JSONException e) {
                // A stored op is always valid JSON; skip it if not.
            }
            if (note == null) {
                db.delete("notes", "id = ?", new String[]{id});
                return;
            }
        }
        store(db, note);
    }

    private void store(SQLiteDatabase db, JSONObject note) {
        ContentValues row = new ContentValues();
        row.put("id", note.optString("id"));
        long created = Times.parse(note.optString("created_at", null));
        row.put("created_at", created < 0 ? System.currentTimeMillis() : created);
        row.put("updated_at", note.optString("updated_at", ""));
        row.put("search", searchText(note));
        row.put("json", note.toString());
        db.insertWithOnConflict("notes", null, row, SQLiteDatabase.CONFLICT_REPLACE);
    }

    static String searchText(JSONObject note) {
        StringBuilder words = new StringBuilder();
        for (String key : new String[]{"title", "summary", "category", "platform", "intent"}) {
            String value = note.optString(key, "");
            if (!"null".equals(value)) words.append(value).append(' ');
        }
        JSONArray points = note.optJSONArray("key_points");
        for (int i = 0; points != null && i < points.length(); i++) words.append(points.optString(i)).append(' ');
        JSONArray tags = note.optJSONArray("note_tags");
        for (int i = 0; tags != null && i < tags.length(); i++) {
            JSONObject tag = tags.optJSONObject(i);
            if (tag != null) words.append(tag.optString("tag")).append(' ');
        }
        JSONArray actions = note.optJSONArray("next_actions");
        for (int i = 0; actions != null && i < actions.length(); i++) {
            JSONObject action = actions.optJSONObject(i);
            if (action != null) words.append(action.optString("text")).append(' ');
        }
        return words.toString().toLowerCase(Locale.ROOT);
    }

    /** Wipe everything: sign-out, or another account signed in. */
    void clear() {
        synchronized (SYNC) {
            SQLiteDatabase db = helper.getWritableDatabase();
            db.beginTransaction();
            try {
                db.delete("notes", null, null);
                db.delete("outbox", null, null);
                db.delete("meta", null, null);
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        }
    }

    // ── Small helpers ─────────────────────────────────────────────────────

    private List<String[]> waiting(int limit) {
        return ops("SELECT op_id, type, note_id, args, at FROM outbox ORDER BY seq LIMIT " + limit, null);
    }

    private List<String[]> waitingFor(String noteId) {
        return ops("SELECT op_id, type, note_id, args, at FROM outbox WHERE note_id = ? ORDER BY seq",
                new String[]{noteId});
    }

    private List<String[]> ops(String sql, String[] args) {
        List<String[]> out = new ArrayList<>();
        try (Cursor c = helper.getReadableDatabase().rawQuery(sql, args)) {
            while (c.moveToNext()) {
                out.add(new String[]{c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4)});
            }
        }
        return out;
    }

    private void forgetOp(String opId) {
        helper.getWritableDatabase().delete("outbox", "op_id = ?", new String[]{opId});
    }

    private JSONArray query(String sql, String[] args) {
        JSONArray out = new JSONArray();
        try (Cursor c = helper.getReadableDatabase().rawQuery(sql, args)) {
            while (c.moveToNext()) {
                try {
                    out.put(new JSONObject(c.getString(0)));
                } catch (JSONException e) {
                    // A row is always written from valid JSON; skip it if not.
                }
            }
        }
        return out;
    }

    private String meta(String key) {
        try (Cursor c = helper.getReadableDatabase().rawQuery("SELECT value FROM meta WHERE key = ?", new String[]{key})) {
            return c.moveToFirst() ? c.getString(0) : null;
        }
    }

    private long longMeta(String key) {
        String value = meta(key);
        try {
            return value == null ? -1 : Long.parseLong(value);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private void putMeta(String key, String value) {
        SQLiteDatabase db = helper.getWritableDatabase();
        if (value == null) {
            db.delete("meta", "key = ?", new String[]{key});
            return;
        }
        ContentValues row = new ContentValues();
        row.put("key", key);
        row.put("value", value);
        db.insertWithOnConflict("meta", null, row, SQLiteDatabase.CONFLICT_REPLACE);
    }

    private static JSONObject find(JSONArray actions, String id) {
        for (int i = 0; actions != null && i < actions.length(); i++) {
            JSONObject a = actions.optJSONObject(i);
            if (a != null && id.equals(a.optString("id"))) return a;
        }
        return null;
    }

    private static boolean allDone(JSONArray actions) {
        for (int i = 0; actions != null && i < actions.length(); i++) {
            JSONObject a = actions.optJSONObject(i);
            if (a != null && !a.optBoolean("done")) return false;
        }
        return true;
    }

    private static int openActions(JSONObject note) {
        JSONArray actions = note.optJSONArray("next_actions");
        int open = 0;
        for (int i = 0; actions != null && i < actions.length(); i++) {
            JSONObject a = actions.optJSONObject(i);
            if (a != null && !a.optBoolean("done")) open++;
        }
        return open;
    }

    private static boolean hasDone(JSONObject note) {
        JSONArray actions = note.optJSONArray("next_actions");
        for (int i = 0; actions != null && i < actions.length(); i++) {
            JSONObject a = actions.optJSONObject(i);
            if (a != null && a.optBoolean("done")) return true;
        }
        return false;
    }

    private static JSONObject put(JSONObject object, String key, Object value) {
        try {
            return object.put(key, value);
        } catch (JSONException e) {
            return object;
        }
    }

    private static void deleteTree(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
