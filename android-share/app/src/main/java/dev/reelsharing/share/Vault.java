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
    private static final String COLLECTIONS = "collections";
    private static final String ALIASES = "collection_aliases";   // [[phone id, server id], ...]
    private static final java.util.concurrent.atomic.AtomicLong VERSION = new java.util.concurrent.atomic.AtomicLong();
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
        if (rows.length() == 0 && isLocal(id)) {
            // A screen opened on a just-shared link: the server has since given it its own id.
            String server = meta(ALIAS + id);
            if (server != null) rows = query("SELECT json FROM notes WHERE id = ?", new String[]{server});
        }
        return rows.length() == 0 ? null : rows.optJSONObject(0);
    }

    // ── Shared links, on the phone before the server answers ──────────────
    //
    // A share shows in the vault at once as a row with a phone id ("local-…"), so you can see
    // that the reel arrived even while Render wakes up. When the server takes the link the row
    // becomes that save; if the answer got lost, the server's row replaces it on the next sync.

    static final String LOCAL = "local-";
    private static final String ALIAS = "alias:", DROPPED = "dropped:", PREVIEW = "preview:";

    static boolean isLocal(String noteId) {
        return noteId != null && noteId.startsWith(LOCAL);
    }

    /** The phone id of a shared link: the same for every way of writing the video's link. */
    static String localId(String url) {
        String key = ShareLinks.key(url);
        return LOCAL + Integer.toHexString((key == null ? url : key).hashCode());
    }

    /** The save of this video already on the phone, whatever its state, or null. */
    JSONObject findByUrl(String url) {
        String key = ShareLinks.key(url);
        String token = ShareLinks.keyToken(key);
        if (key == null || token == null || token.length() < 3) return null;
        String like = "%" + token.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        JSONArray rows = query("SELECT json FROM notes WHERE json LIKE ? ESCAPE '\\' ORDER BY created_at DESC",
                new String[]{like});
        for (int i = 0; i < rows.length(); i++) {
            JSONObject note = rows.optJSONObject(i);
            if (note != null && key.equals(ShareLinks.key(note.optString("original_url", null)))) return note;
        }
        return null;
    }

    /** A link was just shared: in the vault now, marked as on its way. */
    void addShared(String url) {
        try {
            JSONObject note = new JSONObject()
                    .put("id", localId(url))
                    .put("original_url", url)
                    .put("platform", ShareLinks.platform(url))
                    .put("title", "")
                    .put("status", "pending")
                    .put("status_message", "Got it. Sending it to your vault…")
                    .put("created_at", Times.iso(System.currentTimeMillis()))
                    .put("user_state", "new");
            putMeta(DROPPED + localId(url), null);
            store(helper.getWritableDatabase(), withPreview(note, preview(url)));
        } catch (JSONException ignored) {
            // Only plain strings go in.
        }
        VERSION.incrementAndGet();
    }

    /**
     * The caption and picture fetched on the phone (LinkPreview): kept until the server has its
     * own, so the row reads as the reel at once, also after the server's placeholder arrives.
     */
    void previewShared(String url, LinkPreview.Preview p) {
        String key = ShareLinks.key(url);
        if (key == null || p == null) return;
        putMeta(PREVIEW + key, p.toJson().toString());
        JSONObject row = note(localId(url));
        if (row != null && Labels.inProgress(row.optString("status"))) {
            store(helper.getWritableDatabase(), withPreview(row, p));
        }
        VERSION.incrementAndGet();
    }

    /** The phone's preview of this link, or null. */
    LinkPreview.Preview preview(String url) {
        String key = ShareLinks.key(url);
        String json = key == null ? null : meta(PREVIEW + key);
        if (json == null) return null;
        try {
            return LinkPreview.Preview.fromJson(new JSONObject(json));
        } catch (JSONException e) {
            return null;
        }
    }

    /** Fill a save that's still being worked on with the preview, where the server has nothing yet. */
    static JSONObject withPreview(JSONObject note, LinkPreview.Preview p) {
        if (p == null || note == null || !Labels.inProgress(note.optString("status"))) return note;
        try {
            String title = note.optString("title", "").trim();
            if ((title.isEmpty() || "null".equals(title) || title.startsWith("Processing")) && !p.title.isEmpty()) {
                note.put("title", p.title);
            }
            if (!note.optString("thumbnail_url", "").startsWith("https://") && !p.image.isEmpty()) {
                note.put("thumbnail_url", p.image);
            }
            note.put("preview", p.toJson());
        } catch (JSONException ignored) {
            // Plain strings only.
        }
        return note;
    }

    /** The server took the link as {@code noteId}: the phone's row becomes that save. */
    void adoptShared(String url, String noteId) {
        String local = localId(url);
        boolean dropped = meta(DROPPED + local) != null;
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            JSONObject row = note(local);
            db.delete("notes", "id = ?", new String[]{local});
            if (row != null && !dropped && note(noteId) == null) {
                row.put("id", noteId).put("status_message", "Saved. Waiting for its turn…");
                store(db, row);
            }
            putMeta(db, ALIAS + local, noteId);
            putMeta(db, DROPPED + local, null);
            db.setTransactionSuccessful();
        } catch (JSONException ignored) {
            // Only plain strings go in.
        } finally {
            db.endTransaction();
        }
        VERSION.incrementAndGet();
        // Deleted on the phone while it was on its way: delete what the server made of it too.
        if (dropped) delete(noteId);
    }

    /** The link may not have reached the server: the row says so and offers Retry. */
    void failShared(String url, String message) {
        JSONObject row = note(localId(url));
        if (row == null || !isLocal(row.optString("id"))) return;
        try {
            row.put("status", "failed").put("status_message", "Not sent yet").put("error_message", message);
            store(helper.getWritableDatabase(), row);
        } catch (JSONException ignored) {
            // Only plain strings go in.
        }
        VERSION.incrementAndGet();
    }

    /** The link was never sent (signed out): no row for it. */
    void dropShared(String url) {
        helper.getWritableDatabase().delete("notes", "id = ?", new String[]{localId(url)});
        VERSION.incrementAndGet();
    }

    /** Delete and Retry on a row the server doesn't know yet: handled here, never uploaded. */
    private void changeShared(String type, String noteId) {
        JSONObject row = note(noteId);
        if (row == null || !isLocal(row.optString("id"))) {
            // Became a server save meanwhile: do it to that save instead.
            if (row != null) change(type, row.optString("id"), new JSONObject());
            return;
        }
        String url = row.optString("original_url");
        if ("delete".equals(type)) {
            helper.getWritableDatabase().delete("notes", "id = ?", new String[]{noteId});
            SaveJob.cancel(context, url);
            // It may already be on its way: when the server's answer comes, that save is deleted too.
            putMeta(DROPPED + noteId, "1");
        } else if ("retry".equals(type)) {
            SaveJob.Queued queued = SaveJob.enqueue(context, url);
            if (queued == SaveJob.Queued.FAILED) return;
            addShared(url);
            SaveNotices.gotIt(context, url);
        }
        VERSION.incrementAndGet();
    }

    /** Phone ids of shared links still waiting, by video key. */
    private java.util.Map<String, String> waitingShares(SQLiteDatabase db) {
        java.util.Map<String, String> out = new java.util.HashMap<>();
        try (Cursor c = db.rawQuery("SELECT id, json FROM notes WHERE id LIKE 'local-%'", null)) {
            while (c.moveToNext()) {
                try {
                    String key = ShareLinks.key(new JSONObject(c.getString(1)).optString("original_url", null));
                    if (key != null) out.put(key, c.getString(0));
                } catch (JSONException ignored) {
                    // A row is always written from valid JSON.
                }
            }
        }
        return out;
    }

    /** True once the vault has been downloaded at least once on this phone. */
    boolean ready() {
        return meta("cursor") != null || pending() > 0 || count() > 0;
    }

    /**
     * Moves on whenever the vault's contents change (a local change, a pull, a push's answer),
     * so an open screen can tell that it should redraw.
     */
    static long version() {
        return VERSION.get();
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
        return addAction(noteId, UUID.randomUUID().toString(), text);
    }

    /** The same with a known id (the chat names its to-dos itself). Adding it twice changes nothing. */
    boolean addAction(String noteId, String actionId, String text) {
        JSONObject note = note(noteId);
        if (note != null && openActions(note) >= MAX_ACTIONS && !hasDone(note)) return false;
        String clean = text.trim().replaceAll("\\s+", " ");
        if (clean.length() > 140) clean = clean.substring(0, 140);
        change("action_add", noteId, put(put(new JSONObject(), "action_id", actionId), "text", clean));
        return true;
    }

    /** {@code at}: epoch ms, or -1 to take the reminder away. */
    void setReminder(String noteId, long at) {
        change("remind", noteId, put(new JSONObject(), "remind_at", at < 0 ? JSONObject.NULL : Times.iso(at)));
    }

    void deleteAction(String noteId, String actionId) {
        change("action_delete", noteId, put(new JSONObject(), "action_id", actionId));
    }

    void delete(String noteId) {
        change("delete", noteId, new JSONObject());
    }

    /** Saves with a reminder. Asked often, so the database picks the rows, not a read of every save. */
    JSONArray reminders() {
        return query("SELECT json FROM notes WHERE json LIKE '%\"remind_at\":\"%'", null);
    }

    /** Changes the server may not know yet, oldest first: sent along with a chat question. */
    JSONArray pendingOps(int limit) {
        JSONArray out = new JSONArray();
        for (String[] op : waiting(limit)) {
            try {
                out.put(new JSONObject().put("type", op[1]).put("note_id", op[2]).put("args", new JSONObject(op[3])));
            } catch (JSONException ignored) {
                // A stored op is always valid JSON; skip it if not.
            }
        }
        return out;
    }

    /** Saves that share any word with {@code text}, best first: the chat's answer when no AI can be reached. */
    JSONArray searchAny(String text, int limit) {
        List<String> words = ChatText.words(text);
        List<JSONObject> found = new ArrayList<>();
        if (words.isEmpty()) return new JSONArray();
        try (Cursor c = helper.getReadableDatabase().rawQuery("SELECT search, json FROM notes ORDER BY created_at DESC", null)) {
            while (c.moveToNext()) {
                int score = ChatText.score(c.getString(0), words);
                if (score == 0) continue;
                try {
                    found.add(new JSONObject(c.getString(1)).put("_score", score));
                } catch (JSONException ignored) { }
            }
        }
        java.util.Collections.sort(found, (a, b) -> b.optInt("_score") - a.optInt("_score"));
        JSONArray out = new JSONArray();
        for (int i = 0; i < found.size() && i < limit; i++) out.put(found.get(i));
        return out;
    }

    void retry(String noteId) {
        change("retry", noteId, new JSONObject());
    }

    // ── Collections (docs/collections.md) ─────────────────────────────────

    /** Every collection with its number of saves, the biggest first. */
    JSONArray collections() {
        JSONArray list = storedCollections();
        java.util.Map<String, Integer> counts = new java.util.HashMap<>();
        JSONArray all = notes();
        for (int i = 0; i < all.length(); i++) {
            for (String id : collectionIds(all.optJSONObject(i))) {
                Integer n = counts.get(id);
                counts.put(id, n == null ? 1 : n + 1);
            }
        }
        List<JSONObject> sorted = new ArrayList<>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject c = list.optJSONObject(i);
            if (c == null) continue;
            Integer n = counts.get(c.optString("id"));
            try {
                c.put("count", n == null ? 0 : n);
            } catch (JSONException ignored) { }
            sorted.add(c);
        }
        java.util.Collections.sort(sorted, (a, b) -> a.optInt("count") != b.optInt("count")
                ? b.optInt("count") - a.optInt("count")
                : a.optString("name").compareToIgnoreCase(b.optString("name")));
        JSONArray out = new JSONArray();
        for (JSONObject c : sorted) out.put(c);
        return out;
    }

    /**
     * One collection by id. An id the server replaced (it merged a collection made on this
     * phone into a same-named one) still finds it, so a screen opened before the sync works.
     */
    JSONObject collection(String id) {
        String current = resolveCollection(id);
        if (current == null) return null;
        JSONArray list = storedCollections();
        for (int i = 0; i < list.length(); i++) {
            JSONObject c = list.optJSONObject(i);
            if (c != null && current.equals(c.optString("id"))) return c;
        }
        return null;
    }

    /** Saves in one collection, newest first. */
    JSONArray notesIn(String collectionId) {
        String current = resolveCollection(collectionId);
        JSONArray all = notes();
        JSONArray out = new JSONArray();
        for (int i = 0; current != null && i < all.length(); i++) {
            JSONObject note = all.optJSONObject(i);
            if (note != null && collectionIds(note).contains(current)) out.put(note);
        }
        return out;
    }

    static List<String> collectionIds(JSONObject note) {
        return CollectionRules.ids(note);
    }

    /**
     * The id of the collection called {@code name}, made on the phone if there is none yet.
     * Null for a name that is blank once cleaned, or for a new name past the limit of 80
     * (the server would refuse it, and the collection would vanish at the next sync).
     */
    String createCollection(String name) {
        String clean = cleanName(name);
        if (clean.isEmpty()) return null;
        JSONArray list = storedCollections();
        JSONObject existing = CollectionRules.find(list, clean);
        if (existing != null) return existing.optString("id");
        if (list.length() >= CollectionRules.MAX_COLLECTIONS) return null;
        String id = UUID.randomUUID().toString();
        change("collection_create", "", put(put(new JSONObject(), "collection_id", id), "name", clean));
        return id;
    }

    /** The name goes along, so the server can still find or make the collection if it doesn't know the id. */
    void addToCollection(String noteId, String collectionId) {
        addToCollection(noteId, collectionId, null);
    }

    /** fallbackName: sent as the name when the phone doesn't know this collection id. */
    void addToCollection(String noteId, String collectionId, String fallbackName) {
        String id = resolveCollection(collectionId);
        if (id == null || id.isEmpty()) return;
        JSONObject c = collection(id);
        String name = c != null ? c.optString("name") : cleanName(fallbackName);
        change("collection_add", noteId, put(put(new JSONObject(), "collection_id", id), "name", name));
    }

    void removeFromCollection(String noteId, String collectionId) {
        String id = resolveCollection(collectionId);
        if (id == null || id.isEmpty()) return;
        change("collection_remove", noteId, put(new JSONObject(), "collection_id", id));
    }

    /**
     * False when another collection already has that name (matched as the server matches), or
     * when the name is blank once cleaned.
     */
    boolean renameCollection(String collectionId, String name) {
        String id = resolveCollection(collectionId);
        String clean = cleanName(name);
        if (id == null || id.isEmpty() || clean.isEmpty()) return false;  // no name left once cleaned
        if (CollectionRules.find(CollectionRules.without(storedCollections(), id), clean) != null) return false;
        change("collection_rename", "", put(put(new JSONObject(), "collection_id", id), "name", clean));
        return true;
    }

    /** The collection goes; its saves stay. */
    void deleteCollection(String collectionId) {
        String id = resolveCollection(collectionId);
        if (id == null || id.isEmpty()) return;
        change("collection_delete", "", put(new JSONObject(), "collection_id", id));
    }

    private String resolveCollection(String id) {
        if (id == null) return null;
        return CollectionRules.resolve(storedArray(ALIASES), id);
    }

    /** Saves that share collections, tags or a category with this one: worked out on the phone. */
    JSONArray related(String noteId, int limit) {
        JSONObject note = note(noteId);
        JSONArray out = new JSONArray();
        if (note == null) return out;
        List<String> collections = collectionIds(note);
        List<String> tags = tags(note);
        String category = note.optString("category", "");
        List<JSONObject> scored = new ArrayList<>();
        JSONArray all = notes();
        for (int i = 0; i < all.length(); i++) {
            JSONObject other = all.optJSONObject(i);
            if (other == null || noteId.equals(other.optString("id")) || !"done".equals(other.optString("status"))) continue;
            int score = 0;
            for (String c : collectionIds(other)) if (collections.contains(c)) score += 4;
            for (String t : tags(other)) if (tags.contains(t)) score += 1;
            if (!category.isEmpty() && !"null".equals(category) && category.equals(other.optString("category"))) score += 1;
            if (score >= 2) {
                try {
                    scored.add(new JSONObject(other.toString()).put("_score", score));
                } catch (JSONException ignored) { }
            }
        }
        java.util.Collections.sort(scored, (a, b) -> b.optInt("_score") - a.optInt("_score"));
        for (int i = 0; i < scored.size() && i < limit; i++) out.put(scored.get(i));
        return out;
    }

    private static List<String> tags(JSONObject note) {
        List<String> out = new ArrayList<>();
        JSONArray tags = note.optJSONArray("note_tags");
        for (int i = 0; tags != null && i < tags.length(); i++) {
            JSONObject tag = tags.optJSONObject(i);
            if (tag != null) out.add(tag.optString("tag").toLowerCase(Locale.ROOT));
        }
        return out;
    }

    /** The same cleaning as the server's normalize_name (CollectionRules). */
    static String cleanName(String name) {
        return CollectionRules.cleanName(name);
    }

    /** "Recipe", "recipes " and "Recipes" are one collection (the server's same_name, ported). */
    static boolean sameName(String a, String b) {
        return CollectionRules.sameName(a, b);
    }

    /**
     * The collections without counting saves: cheap, no save is read. A "count" field, where
     * present, is the server's at the last pull; {@link #collections()} counts on the phone.
     */
    JSONArray storedCollections() {
        return storedArray(COLLECTIONS);
    }

    /**
     * A collections list straight from the server (a command box answer), shown at once: the
     * collection changes still waiting in the outbox are applied on top, as a pull does.
     */
    void adoptCollections(JSONArray list) {
        if (list == null) return;
        // Not under the SYNC lock: the UI thread would wait for a whole sync. A pull that lands
        // later with an older list is corrected by the next one.
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            putCollections(db, rebaseCollections(list));
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        VERSION.incrementAndGet();
    }

    /** The server's list with the waiting create, rename and delete ops applied on top. */
    private JSONArray rebaseCollections(JSONArray list) {
        JSONArray out = list;
        for (String[] op : ops("SELECT op_id, type, note_id, args, at FROM outbox WHERE note_id = '' ORDER BY seq", null)) {
            try {
                out = CollectionRules.applyToList(out, op[1], new JSONObject(op[3]));
            } catch (JSONException ignored) {
                // A stored op is always valid JSON; skip it if not.
            }
        }
        return out;
    }

    private JSONArray storedArray(String key) {
        String raw = meta(key);
        if (raw == null) return new JSONArray();
        try {
            return new JSONArray(raw);
        } catch (JSONException e) {
            return new JSONArray();
        }
    }

    /** Store a new collections list; saves in a collection whose name changed get new search words. */
    private void putCollections(SQLiteDatabase db, JSONArray list) {
        JSONArray before = storedCollections();
        putMeta(db, COLLECTIONS, list.toString());
        reindex(db, CollectionRules.changedNames(before, list));
    }

    /** Search finds saves by their collections' names, so a rename re-stores the saves in it. */
    private void reindex(SQLiteDatabase db, java.util.Set<String> changed) {
        if (changed.isEmpty()) return;
        JSONArray all = notes();
        for (int i = 0; i < all.length(); i++) {
            JSONObject note = all.optJSONObject(i);
            if (note == null) continue;
            for (String id : collectionIds(note)) {
                if (changed.contains(id)) {
                    store(db, note);
                    break;
                }
            }
        }
    }

    private void change(String type, String noteId, JSONObject args) {
        if (isLocal(noteId)) {
            // Only Delete and Retry make sense before the server has the link.
            if ("delete".equals(type) || "retry".equals(type)) changeShared(type, noteId);
            return;
        }
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            if (noteId.isEmpty()) {
                // A change to a collection itself: update the list, and drop a deleted one from its saves.
                if ("collection_delete".equals(type)) {
                    JSONArray members = notesIn(args.optString("collection_id"));
                    for (int i = 0; i < members.length(); i++) store(db, apply(members.optJSONObject(i), type, args));
                }
                putCollections(db, CollectionRules.applyToList(storedCollections(), type, args));
            } else {
                JSONObject note = note(noteId);
                if (note != null) {
                    JSONObject next = apply(note, type, args);
                    if (next == null) db.delete("notes", "id = ?", new String[]{noteId});
                    else store(db, next);
                }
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
        VERSION.incrementAndGet();
        SyncJob.schedule(context);
        // Done, archived, deleted and "remind me" all change which reminder is next.
        if ("remind".equals(type) || "state".equals(type) || "delete".equals(type) || "action_done".equals(type)) {
            Reminders.arm(context);
        }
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
                case "remind":
                    return note.put("remind_at", args.isNull("remind_at") ? JSONObject.NULL : args.optString("remind_at"));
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
                case "collection_add":
                case "collection_remove":
                case "collection_delete":
                    return CollectionRules.applyToNote(note, type, args);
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
        Reminders.arm(context);   // a reminder may have been set, moved or cleared elsewhere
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
                        // Those changes are still shown on their saves, and a delta pull only brings
                        // saves that changed on the server: download everything once to undo them.
                        putMeta("cursor", null);
                        continue;
                    }
                    throw e;
                }
                JSONArray results = answer.optJSONArray("results");
                JSONArray rows = answer.optJSONArray("notes");
                SQLiteDatabase db = helper.getWritableDatabase();
                db.beginTransaction();
                try {
                    for (int i = 0; results != null && i < results.length(); i++) {
                        JSONObject result = results.optJSONObject(i);
                        if (result == null) continue;
                        String outcome = result.optString("outcome");
                        if ("gone".equals(outcome) || "rejected".equals(outcome)) {
                            Log.w(TAG, "Sync: change " + outcome + ": " + result.optString("detail"));
                        }
                        forgetOp(result.optString("id"));
                    }
                    // A collection made here may live under another id on the server (merged into a
                    // same-named one, or the id was taken): move everything on the phone to it.
                    for (java.util.Map.Entry<String, String> merged : CollectionRules.merges(ops, results).entrySet()) {
                        mergeCollection(db, merged.getKey(), merged.getValue());
                    }
                    // A rejected or gone change is undone here: the server's row replaces the local one.
                    for (int i = 0; rows != null && i < rows.length(); i++) {
                        JSONObject row = rows.optJSONObject(i);
                        if (row != null) storeServerRow(db, row);
                    }
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
                VERSION.incrementAndGet();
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
                // The whole list comes on every page; each replaces the last, with waiting ops on top.
                JSONArray collections = page.optJSONArray("collections");
                if (collections != null) putCollections(db, rebaseCollections(collections));
                JSONArray rows = page.optJSONArray("notes");
                java.util.Map<String, String> shares = waitingShares(db);
                for (int i = 0; rows != null && i < rows.length(); i++) {
                    JSONObject row = rows.optJSONObject(i);
                    if (row == null) continue;
                    storeServerRow(db, row);
                    // A link shared from this phone whose answer got lost: the server's row replaces it.
                    String local = shares.isEmpty() ? null : shares.remove(ShareLinks.key(row.optString("original_url", null)));
                    if (local != null) {
                        db.delete("notes", "id = ?", new String[]{local});
                        putMeta(db, ALIAS + local, row.optString("id"));
                    }
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
            VERSION.incrementAndGet();
            cursor = page.optString("cursor", cursor);
            first = false;
            if (!page.optBoolean("more")) break;
        }
        putMeta("cursor", cursor);
        putMeta("synced_at", String.valueOf(System.currentTimeMillis()));
    }

    /**
     * The server keeps collection {@code from} (made on this phone) as {@code to}: waiting ops,
     * the list and the saves' links move to {@code to}, and {@code from} is remembered so a
     * screen still holding it finds the collection. A waiting delete of {@code from} is dropped:
     * it was meant for the phone's new collection, not the existing one it was merged into.
     */
    private void mergeCollection(SQLiteDatabase db, String from, String to) {
        for (String[] op : ops("SELECT op_id, type, note_id, args, at FROM outbox WHERE args LIKE ? ORDER BY seq",
                new String[]{"%" + from + "%"})) {
            try {
                JSONObject next = CollectionRules.rewriteOp(op[1], new JSONObject(op[3]), from, to);
                if (next == null) {
                    forgetOp(op[0]);
                } else {
                    ContentValues args = new ContentValues();
                    args.put("args", next.toString());
                    db.update("outbox", args, "op_id = ?", new String[]{op[0]});
                }
            } catch (JSONException ignored) {
                // A stored op is always valid JSON; leave it if not.
            }
        }
        putCollections(db, CollectionRules.rewriteList(storedCollections(), from, to));
        JSONArray all = notes();
        for (int i = 0; i < all.length(); i++) {
            JSONObject note = all.optJSONObject(i);
            if (note != null && CollectionRules.rewriteNote(note, from, to)) store(db, note);
        }
        putMeta(db, ALIASES, CollectionRules.remember(storedArray(ALIASES), from, to).toString());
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
        String original = note.optString("original_url", null);
        if (original != null && original.startsWith("http")) {
            if (Labels.inProgress(note.optString("status"))) note = withPreview(note, preview(original));
            else if ("done".equals(note.optString("status")) && ShareLinks.key(original) != null) {
                putMeta(db, PREVIEW + ShareLinks.key(original), null);   // the server's own title and cover now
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
        row.put("search", searchFor(note));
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
        for (String topic : Labels.topics(note)) words.append(topic).append(' ');
        JSONArray actions = note.optJSONArray("next_actions");
        for (int i = 0; actions != null && i < actions.length(); i++) {
            JSONObject action = actions.optJSONObject(i);
            if (action != null) words.append(action.optString("text")).append(' ');
        }
        return words.toString().toLowerCase(Locale.ROOT);
    }

    /** Search also finds saves by the name of a collection they're in. */
    private String searchFor(JSONObject note) {
        StringBuilder words = new StringBuilder(searchText(note));
        for (String id : collectionIds(note)) {
            JSONObject c = collection(id);
            if (c != null) words.append(' ').append(c.optString("name").toLowerCase(Locale.ROOT));
        }
        return words.toString();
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
                db.delete("chat", null, null);
                db.delete("chats", null, null);
                db.delete("chat_ops", null, null);
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        }
        VERSION.incrementAndGet();
        Chat.rememberSettings(context, null);
        Reminders.clear(context);
    }

    // ── Small helpers ─────────────────────────────────────────────────────

    private List<String[]> waiting(int limit) {
        return ops("SELECT op_id, type, note_id, args, at FROM outbox ORDER BY seq LIMIT " + limit, null);
    }

    private List<String[]> waitingFor(String noteId) {
        return ops("SELECT op_id, type, note_id, args, at FROM outbox"
                + " WHERE note_id = ? OR (note_id = '' AND type = 'collection_delete') ORDER BY seq",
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
        putMeta(helper.getWritableDatabase(), key, value);
    }

    private static void putMeta(SQLiteDatabase db, String key, String value) {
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
