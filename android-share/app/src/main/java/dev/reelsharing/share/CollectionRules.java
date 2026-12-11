package dev.reelsharing.share;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Collections on the phone, without Android, so the JVM unit tests can run it
 * (docs/collections.md, docs/local-first-sync.md).
 *
 *   names   cleanName, sameName and find behave like services/collections.py, so the phone
 *           reuses a collection exactly when the server would merge into it
 *   list    a collection-level change (create, rename, delete) applied to the list
 *   links   a save's note_collections changed by add, remove and delete
 *   merges  POST /sync/ops answers a collection op with the collection's id on the server.
 *           When that isn't the id the phone made, the phone moves everything to it
 */
final class CollectionRules {
    static final int MAX_COLLECTIONS = 80;
    static final int MAX_NAME = 40;
    static final int MAX_ALIASES = 100;
    // The same characters as services/collections.py _QUOTES: " ' ` “ ” ‘ ’ « » #
    private static final String QUOTES = "\"'`“”‘’«»#";

    private CollectionRules() {}

    // ── Names (keep in step with normalize_name and same_name on the server) ──

    /** Whitespace collapsed, quotes and '#' stripped, an all-lower-case name capitalized, 40 characters at most. */
    static String cleanName(String value) {
        if (value == null) return "";
        StringBuilder words = new StringBuilder();
        boolean space = false;
        for (int i = 0; i < value.length(); ) {
            int cp = value.codePointAt(i);
            i += Character.charCount(cp);
            if (isSpace(cp)) {
                space = words.length() > 0;
                continue;
            }
            int type = Character.getType(cp);
            if (type == Character.CONTROL || type == Character.SURROGATE) continue;  // the server drops them too
            if (space) {
                words.append(' ');
                space = false;
            }
            words.appendCodePoint(cp);
        }
        String name = strip(words.toString());
        if (isLower(name)) {
            int first = Character.charCount(name.codePointAt(0));
            name = name.substring(0, first).toUpperCase(Locale.ROOT) + name.substring(first);
        }
        if (name.codePointCount(0, name.length()) > MAX_NAME) {
            name = name.substring(0, name.offsetByCodePoints(0, MAX_NAME));  // never splits an emoji
        }
        int end = name.length();
        while (end > 0 && name.charAt(end - 1) == ' ') end--;
        return name.substring(0, end);
    }

    /** One collection? Case and a plural "s"/"es" don't count; near-identical spellings match. */
    static boolean sameName(String a, String b) {
        List<String> sa = stems(a);
        List<String> sb = stems(b);
        if (sa.get(0).isEmpty() || sb.get(0).isEmpty()) return false;
        for (String s : sa) if (sb.contains(s)) return true;
        String ka = shortest(sa);
        String kb = shortest(sb);
        // "Goa trip 2025" and "Goa trip 2026" are 0.92 alike but are different trips.
        if (!digitRuns(ka).equals(digitRuns(kb))) return false;
        return ratio(ka, kb) >= 0.88;
    }

    /** The collection called {@code name}: an exact (case-folded) match first, then sameName. */
    static JSONObject find(JSONArray list, String name) {
        String clean = cleanName(name);
        if (clean.isEmpty() || list == null) return null;
        String key = fold(clean);
        for (int i = 0; i < list.length(); i++) {
            JSONObject c = list.optJSONObject(i);
            if (c != null && fold(text(c, "name")).equals(key)) return c;
        }
        for (int i = 0; i < list.length(); i++) {
            JSONObject c = list.optJSONObject(i);
            if (c != null && sameName(text(c, "name"), clean)) return c;
        }
        return null;
    }

    /** The list without one collection: who else a rename would clash with. */
    static JSONArray without(JSONArray list, String id) {
        JSONArray out = new JSONArray();
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject c = list.optJSONObject(i);
            if (c != null && !id.equals(text(c, "id"))) out.put(c);
        }
        return out;
    }

    private static boolean isSpace(int cp) {
        // Python's str.split(): Unicode whitespace, no-break spaces and U+0085 included.
        return Character.isWhitespace(cp) || Character.isSpaceChar(cp) || cp == 0x85;
    }

    private static String strip(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && (s.charAt(start) == ' ' || QUOTES.indexOf(s.charAt(start)) >= 0)) start++;
        while (end > start && (s.charAt(end - 1) == ' ' || QUOTES.indexOf(s.charAt(end - 1)) >= 0)) end--;
        return s.substring(start, end);
    }

    /** Python's str.islower(): at least one cased character, and none upper or title case. */
    private static boolean isLower(String s) {
        boolean cased = false;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isUpperCase(cp) || Character.isTitleCase(cp)) return false;
            if (Character.isLowerCase(cp)) cased = true;
        }
        return cased;
    }

    /** Close to Python's casefold(): "Straße" and "STRASSE" fold alike. */
    private static String fold(String s) {
        return s.toUpperCase(Locale.ROOT).toLowerCase(Locale.ROOT);
    }

    private static List<String> stems(String name) {
        String key = fold(cleanName(name));
        List<String> out = new ArrayList<>();
        out.add(key);
        int length = key.codePointCount(0, key.length());
        for (String suffix : new String[]{"es", "s"}) {  // "recipes" → "recipe", "dishes" → "dish"
            if (key.endsWith(suffix) && length - suffix.length() >= 3) {
                out.add(key.substring(0, key.length() - suffix.length()));
            }
        }
        return out;
    }

    private static String shortest(List<String> stems) {
        String best = stems.get(0);
        for (String s : stems) {
            if (s.codePointCount(0, s.length()) < best.codePointCount(0, best.length())) best = s;
        }
        return best;
    }

    private static List<String> digitRuns(String s) {
        List<String> runs = new ArrayList<>();
        StringBuilder run = new StringBuilder();
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isDigit(cp)) {
                run.appendCodePoint(cp);
            } else if (run.length() > 0) {
                runs.add(run.toString());
                run.setLength(0);
            }
        }
        if (run.length() > 0) runs.add(run.toString());
        return runs;
    }

    /** Python's difflib.SequenceMatcher(None, a, b).ratio() (names are far below its 200-item autojunk). */
    static double ratio(String a, String b) {
        int[] x = codePoints(a);
        int[] y = codePoints(b);
        if (x.length + y.length == 0) return 1.0;
        return 2.0 * matches(x, 0, x.length, y, 0, y.length) / (x.length + y.length);
    }

    private static int matches(int[] a, int alo, int ahi, int[] b, int blo, int bhi) {
        if (alo >= ahi || blo >= bhi) return 0;
        // The longest common block; ties go to the earliest in a, then in b (as difflib picks).
        int besti = alo, bestj = blo, best = 0;
        int[] previous = new int[b.length + 1];
        for (int i = alo; i < ahi; i++) {
            int[] current = new int[b.length + 1];
            for (int j = blo; j < bhi; j++) {
                if (a[i] != b[j]) continue;
                int k = (j > blo ? previous[j - 1] : 0) + 1;
                current[j] = k;
                if (k > best) {
                    besti = i - k + 1;
                    bestj = j - k + 1;
                    best = k;
                }
            }
            previous = current;
        }
        if (best == 0) return 0;
        return best + matches(a, alo, besti, b, blo, bestj)
                + matches(a, besti + best, ahi, b, bestj + best, bhi);
    }

    private static int[] codePoints(String s) {
        int[] out = new int[s.codePointCount(0, s.length())];
        for (int i = 0, n = 0; i < s.length(); n++) {
            out[n] = s.codePointAt(i);
            i += Character.charCount(out[n]);
        }
        return out;
    }

    // ── The list and a save's links ────────────────────────────────────────

    /** A collection-level change (create, rename, delete) on the list, as the server will apply it. */
    static JSONArray applyToList(JSONArray list, String type, JSONObject args) {
        String id = text(args, "collection_id");
        JSONArray out = new JSONArray();
        boolean found = false;
        try {
            for (int i = 0; list != null && i < list.length(); i++) {
                JSONObject c = list.optJSONObject(i);
                if (c == null) continue;
                if (id.equals(text(c, "id"))) {
                    found = true;
                    if ("collection_delete".equals(type)) continue;
                    if ("collection_rename".equals(type)) c.put("name", text(args, "name"));
                }
                out.put(c);
            }
            if ("collection_create".equals(type) && !found && !id.isEmpty()) {
                out.put(new JSONObject().put("id", id).put("name", text(args, "name"))
                        .put("emoji", JSONObject.NULL).put("description", JSONObject.NULL).put("source", "user"));
            }
        } catch (JSONException ignored) {
            // put() only throws for non-finite numbers.
        }
        return out;
    }

    /** The collection ids a save is in, in order, without repeats. */
    static List<String> ids(JSONObject note) {
        List<String> ids = new ArrayList<>();
        JSONArray links = note == null ? null : note.optJSONArray("note_collections");
        for (int i = 0; links != null && i < links.length(); i++) {
            JSONObject link = links.optJSONObject(i);
            String id = link == null ? "" : text(link, "collection_id");
            if (!id.isEmpty() && !ids.contains(id)) ids.add(id);
        }
        return ids;
    }

    /** collection_add, collection_remove and collection_delete on a save's links. Other types: unchanged. */
    static JSONObject applyToNote(JSONObject note, String type, JSONObject args) {
        String id = text(args, "collection_id");
        try {
            if ("collection_add".equals(type)) {
                if (id.isEmpty() || ids(note).contains(id)) return note;
                JSONArray links = note.optJSONArray("note_collections");
                if (links == null) {
                    links = new JSONArray();
                    note.put("note_collections", links);
                }
                links.put(new JSONObject().put("collection_id", id));
            } else if ("collection_remove".equals(type) || "collection_delete".equals(type)) {
                JSONArray links = note.optJSONArray("note_collections");
                JSONArray kept = new JSONArray();
                for (int i = 0; links != null && i < links.length(); i++) {
                    JSONObject link = links.optJSONObject(i);
                    if (link != null && !id.equals(text(link, "collection_id"))) kept.put(link);
                }
                note.put("note_collections", kept);
            }
        } catch (JSONException ignored) {
            // put() only throws for non-finite numbers.
        }
        return note;
    }

    // ── Merges: the server kept another id for a collection the phone made ──

    /**
     * phone id → server id, from one push: every result whose collection_id isn't the id its
     * op sent (the server merged the phone's new collection into a same-named one, or the
     * phone's id was taken).
     */
    static Map<String, String> merges(JSONArray sent, JSONArray results) {
        Map<String, String> asked = new HashMap<>();
        for (int i = 0; sent != null && i < sent.length(); i++) {
            JSONObject op = sent.optJSONObject(i);
            if (op == null || !text(op, "type").startsWith("collection_")) continue;
            JSONObject args = op.optJSONObject("args");
            String id = args == null ? "" : text(args, "collection_id");
            if (!id.isEmpty()) asked.put(text(op, "id"), id);
        }
        Map<String, String> out = new HashMap<>();
        for (int i = 0; results != null && i < results.length(); i++) {
            JSONObject result = results.optJSONObject(i);
            if (result == null) continue;
            String server = text(result, "collection_id");
            String phone = asked.get(text(result, "id"));
            if (phone != null && !server.isEmpty() && !phone.equals(server)) out.put(phone, server);
        }
        return out;
    }

    /**
     * A waiting op after collection {@code from} turned out to be {@code to} on the server:
     * the op's new args, or null when the op is dropped. A delete is dropped: the phone
     * deleted the collection it had just made, not the existing one it was merged into
     * (the server treats a delete in the same batch the same way).
     */
    static JSONObject rewriteOp(String type, JSONObject args, String from, String to) {
        if (!from.equals(text(args, "collection_id"))) return args;
        if ("collection_delete".equals(type) || "collection_create".equals(type)) return null;
        try {
            return args.put("collection_id", to);
        } catch (JSONException e) {
            return args;
        }
    }

    /** The list with {@code from} turned into {@code to} (or dropped, when {@code to} is already there). */
    static JSONArray rewriteList(JSONArray list, String from, String to) {
        boolean hasTo = false;
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject c = list.optJSONObject(i);
            if (c != null && to.equals(text(c, "id"))) hasTo = true;
        }
        JSONArray out = new JSONArray();
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject c = list.optJSONObject(i);
            if (c == null) continue;
            if (from.equals(text(c, "id"))) {
                if (hasTo) continue;
                try {
                    c.put("id", to);
                } catch (JSONException ignored) { }
            }
            out.put(c);
        }
        return out;
    }

    /** Moves a save's link from {@code from} to {@code to}. False when the save wasn't in {@code from}. */
    static boolean rewriteNote(JSONObject note, String from, String to) {
        List<String> before = ids(note);
        if (!before.contains(from)) return false;
        JSONArray links = new JSONArray();
        List<String> seen = new ArrayList<>();
        try {
            for (String id : before) {
                String next = from.equals(id) ? to : id;
                if (seen.contains(next)) continue;
                seen.add(next);
                links.put(new JSONObject().put("collection_id", next));
            }
            note.put("note_collections", links);
        } catch (JSONException ignored) { }
        return true;
    }

    /** Where an id the UI still holds lives now. aliases: [[from, to], ...], oldest first. */
    static String resolve(JSONArray aliases, String id) {
        if (id == null) return null;
        String current = id;
        for (int hop = 0; hop < 8; hop++) {
            String next = null;
            for (int i = 0; aliases != null && i < aliases.length(); i++) {
                JSONArray pair = aliases.optJSONArray(i);
                if (pair != null && current.equals(pair.optString(0))) next = pair.optString(1);
            }
            if (next == null || next.isEmpty() || next.equals(current)) return current;
            current = next;
        }
        return current;
    }

    /** aliases plus from → to, keeping the newest {@link #MAX_ALIASES}. */
    static JSONArray remember(JSONArray aliases, String from, String to) {
        JSONArray all = new JSONArray();
        for (int i = 0; aliases != null && i < aliases.length(); i++) {
            JSONArray pair = aliases.optJSONArray(i);
            if (pair != null && !from.equals(pair.optString(0))) all.put(pair);
        }
        all.put(new JSONArray().put(from).put(to));
        JSONArray out = new JSONArray();
        for (int i = Math.max(0, all.length() - MAX_ALIASES); i < all.length(); i++) out.put(all.opt(i));
        return out;
    }

    /** Ids whose name differs between two lists, or that are in only one: their saves need new search words. */
    static Set<String> changedNames(JSONArray before, JSONArray after) {
        Map<String, String> old = names(before);
        Map<String, String> now = names(after);
        Set<String> out = new HashSet<>();
        for (Map.Entry<String, String> e : old.entrySet()) {
            if (!e.getValue().equals(now.get(e.getKey()))) out.add(e.getKey());
        }
        for (String id : now.keySet()) if (!old.containsKey(id)) out.add(id);
        return out;
    }

    private static Map<String, String> names(JSONArray list) {
        Map<String, String> out = new HashMap<>();
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject c = list.optJSONObject(i);
            if (c != null && !text(c, "id").isEmpty()) out.put(text(c, "id"), text(c, "name"));
        }
        return out;
    }

    /** A string field; "" when missing or JSON null (optString would give "null"). */
    static String text(JSONObject object, String key) {
        if (object == null || object.isNull(key)) return "";
        Object value = object.opt(key);
        return value instanceof String ? (String) value : String.valueOf(value);
    }
}
