package dev.reelsharing.share;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * Collections on the phone (CollectionRules): names match the server's rules, and the phone
 * follows the server when it keeps a collection made offline under another id.
 * Expected values come from backend/services/collections.py (normalize_name, same_name) and
 * Python's difflib.
 */
public final class CollectionRulesTest {
    private static JSONObject collection(String id, String name) throws Exception {
        return new JSONObject().put("id", id).put("name", name);
    }

    private static JSONObject args(String collectionId) throws Exception {
        return new JSONObject().put("collection_id", collectionId);
    }

    private static JSONObject note(String... collectionIds) throws Exception {
        JSONArray links = new JSONArray();
        for (String id : collectionIds) links.put(new JSONObject().put("collection_id", id));
        return new JSONObject().put("id", "n1").put("note_collections", links);
    }

    @Test public void cleanNameMatchesTheServer() {
        String[][] cases = {
                {"  \"#goa    trip\"  ", "Goa trip"},
                {"#recipes", "Recipes"},
                {"iPhone tips", "iPhone tips"},
                {"BBQ", "BBQ"},
                {"3d printing", "3d printing"},
                {"  \"  \" ", ""},
                {"«Goa» trip", "Goa» trip"},
                {"`goa`", "Goa"},
                {"“goa”", "Goa"},
                {"goa\u0000 trip\ud800", "Goa trip"},       // control character and lone surrogate dropped
                {"goa\t\n trip", "Goa trip"},
                {" goa trip ", "Goa trip"},         // no-break and em spaces count as spaces
                {"élan vital", "Élan vital"},
                {"straße food", "Straße food"},
                {"ÉCOLE", "ÉCOLE"},
                {"123", "123"},
        };
        for (String[] c : cases) assertEquals(c[0], c[1], CollectionRules.cleanName(c[0]));
        assertEquals("", CollectionRules.cleanName(null));
        assertEquals("X" + repeat("x", 39), CollectionRules.cleanName(repeat("x", 90)));
        assertEquals("A " + repeat("b", 38), CollectionRules.cleanName("a " + repeat("b", 39)));
        // 40 characters, not 40 UTF-16 units: an emoji is never cut in half.
        String palms = CollectionRules.cleanName(repeat("🌴", 45));
        assertEquals(40, palms.codePointCount(0, palms.length()));
        assertEquals(repeat("🌴", 40), palms);
    }

    @Test public void sameNameMatchesTheServer() {
        String[][] same = {
                {"Recipe", "Recipes"}, {"Dish", "dishes"}, {"Goa trip", "goa  trip"},
                {"Weeknight dinners", "Weeknight dinner"}, {"Blender tricks", "Blendr tricks"},
                {"#Recipes", "recipe"}, {"Movies", "Movie"}, {"Goa trip", "Goa trips"}, {"Goa trip", "goa trips"},
                {"Bus", "Buses"}, {"Travel", "Travels"}, {"Design tools", "Design tool"},
                {"Odisha travel", "Odisha travels"}, {"Wildlife", "Wild life"}, {"Boxes", "Box"},
                {"Street food", "Street foods"}, {"Blender tips", "Blender trips"},
        };
        String[][] different = {
                {"Cooking", "Coding"}, {"Goa trip 2025", "Goa trip 2026"}, {"Tips", "Trips"},
                {"Recipes", "Desserts"}, {"Gas", "Ga"}, {"Goa trip", "Goa trlp"}, {"Gaming", "Games"},
                {"abc", "abd"}, {"Home workouts", "Home workout ideas"}, {"", ""}, {null, "Recipes"},
        };
        for (String[] c : same) {
            assertTrue(c[0] + " / " + c[1], CollectionRules.sameName(c[0], c[1]));
            assertTrue(c[1] + " / " + c[0], CollectionRules.sameName(c[1], c[0]));
        }
        for (String[] c : different) {
            assertFalse(c[0] + " / " + c[1], CollectionRules.sameName(c[0], c[1]));
            assertFalse(c[1] + " / " + c[0], CollectionRules.sameName(c[1], c[0]));
        }
    }

    @Test public void ratioIsDifflibs() {
        assertEquals(0.875, CollectionRules.ratio("goa trip", "goa trlp"), 1e-9);
        assertEquals(6.0 / 7, CollectionRules.ratio("tip", "trip"), 1e-9);
        assertEquals(0.7692307692307693, CollectionRules.ratio("cooking", "coding"), 1e-9);
        assertEquals(0.8, CollectionRules.ratio("abxcd", "abcxd"), 1e-9);
        assertEquals(0.5294117647058824, CollectionRules.ratio("weeknight dinners", "dinners weeknight"), 1e-9);
        assertEquals(0.5, CollectionRules.ratio("aaab", "abaa"), 1e-9);
        assertEquals(0.3, CollectionRules.ratio("qabxcabjabc", "abcjbacxq"), 1e-9);
        assertEquals(1.0, CollectionRules.ratio("", ""), 1e-9);
    }

    @Test public void findPrefersAnExactMatchAndSkipsItselfOnRename() throws Exception {
        JSONArray list = new JSONArray().put(collection("a", "Recipe")).put(collection("b", "Recipes"))
                .put(new JSONObject().put("id", "c").put("name", JSONObject.NULL));
        assertEquals("b", CollectionRules.find(list, "recipes").getString("id"));
        assertEquals("a", CollectionRules.find(list, "RECIPE").getString("id"));
        assertNull(CollectionRules.find(list, "  "));
        assertNull(CollectionRules.find(list, "null"));
        // Renaming "Recipe" to "recipe" is fine; to "Recipes " clashes with b.
        JSONArray others = CollectionRules.without(list, "a");
        assertEquals("b", CollectionRules.find(others, "Recipes ").getString("id"));
        assertEquals("b", CollectionRules.find(others, "recipe").getString("id"));
        assertNull(CollectionRules.find(CollectionRules.without(list, "b"), "Desserts"));
    }

    @Test public void listChanges() throws Exception {
        JSONArray list = new JSONArray().put(collection("a", "Goa trip")).put(collection("b", "Pasta"));
        list = CollectionRules.applyToList(list, "collection_create", args("c").put("name", "Wildlife"));
        list = CollectionRules.applyToList(list, "collection_create", args("a").put("name", "Again"));  // already there
        list = CollectionRules.applyToList(list, "collection_rename", args("b").put("name", "Weeknight dinners"));
        list = CollectionRules.applyToList(list, "collection_delete", args("a"));
        list = CollectionRules.applyToList(list, "collection_rename", args("zz").put("name", "Nope"));   // unknown: no-op
        assertEquals(2, list.length());
        assertEquals("Weeknight dinners", list.getJSONObject(0).getString("name"));
        assertEquals("c", list.getJSONObject(1).getString("id"));
        assertEquals("user", list.getJSONObject(1).getString("source"));
        assertTrue(list.getJSONObject(1).isNull("emoji"));
    }

    @Test public void linksOnASave() throws Exception {
        JSONObject n = note("a");
        CollectionRules.applyToNote(n, "collection_add", args("b"));
        CollectionRules.applyToNote(n, "collection_add", args("b"));                  // twice is once
        assertEquals(Arrays.asList("a", "b"), CollectionRules.ids(n));
        CollectionRules.applyToNote(n, "collection_remove", args("a"));
        assertEquals(Arrays.asList("b"), CollectionRules.ids(n));
        CollectionRules.applyToNote(n, "collection_delete", args("b"));
        assertEquals(Arrays.asList(), CollectionRules.ids(n));
        JSONObject bare = new JSONObject().put("id", "n2");
        CollectionRules.applyToNote(bare, "collection_add", args("a"));
        assertEquals(Arrays.asList("a"), CollectionRules.ids(bare));
        CollectionRules.applyToNote(bare, "opened", args("a"));                     // not a collection op
        assertEquals(Arrays.asList("a"), CollectionRules.ids(bare));
    }

    @Test public void mergesComeFromResultsThatNameAnotherCollection() throws Exception {
        JSONArray sent = new JSONArray()
                .put(new JSONObject().put("id", "op1").put("type", "collection_create").put("note_id", "")
                        .put("args", args("phone").put("name", "Goa trip")))
                .put(new JSONObject().put("id", "op2").put("type", "collection_add").put("note_id", "n1")
                        .put("args", args("phone").put("name", "Goa trip")))
                .put(new JSONObject().put("id", "op3").put("type", "collection_create").put("note_id", "")
                        .put("args", args("kept").put("name", "Pasta")))
                .put(new JSONObject().put("id", "op4").put("type", "opened").put("note_id", "n1")
                        .put("args", new JSONObject()));
        JSONArray results = new JSONArray()
                .put(new JSONObject().put("id", "op1").put("outcome", "applied").put("collection_id", "server"))
                .put(new JSONObject().put("id", "op2").put("outcome", "duplicate").put("collection_id", "server"))
                .put(new JSONObject().put("id", "op3").put("outcome", "applied").put("collection_id", "kept"))
                .put(new JSONObject().put("id", "op4").put("outcome", "applied"));
        Map<String, String> merges = CollectionRules.merges(sent, results);
        assertEquals(1, merges.size());
        assertEquals("server", merges.get("phone"));
        // An older server sends no collection_id: nothing moves.
        JSONArray old = new JSONArray().put(new JSONObject().put("id", "op1").put("outcome", "applied"));
        assertTrue(CollectionRules.merges(sent, old).isEmpty());
    }

    @Test public void waitingOpsListAndSavesMoveToTheServersId() throws Exception {
        JSONObject add = CollectionRules.rewriteOp("collection_add", args("phone").put("name", "Goa trip"), "phone", "server");
        assertEquals("server", add.getString("collection_id"));
        assertEquals("Goa trip", add.getString("name"));
        assertEquals("server", CollectionRules.rewriteOp("collection_rename", args("phone").put("name", "Goa 2027"),
                "phone", "server").getString("collection_id"));
        assertEquals("server", CollectionRules.rewriteOp("collection_remove", args("phone"), "phone", "server")
                .getString("collection_id"));
        // Deleting the collection the phone had just made doesn't delete the one it was merged into.
        assertNull(CollectionRules.rewriteOp("collection_delete", args("phone"), "phone", "server"));
        assertEquals("other", CollectionRules.rewriteOp("collection_delete", args("other"), "phone", "server")
                .getString("collection_id"));

        JSONArray known = new JSONArray().put(collection("phone", "Goa trip")).put(collection("server", "Goa trips"));
        JSONArray merged = CollectionRules.rewriteList(known, "phone", "server");
        assertEquals(1, merged.length());
        assertEquals("Goa trips", merged.getJSONObject(0).getString("name"));
        JSONArray renamed = CollectionRules.rewriteList(new JSONArray().put(collection("phone", "Goa trip")), "phone", "server");
        assertEquals("server", renamed.getJSONObject(0).getString("id"));
        assertEquals("Goa trip", renamed.getJSONObject(0).getString("name"));

        JSONObject both = note("phone", "x", "server");
        assertTrue(CollectionRules.rewriteNote(both, "phone", "server"));
        assertEquals(Arrays.asList("server", "x"), CollectionRules.ids(both));
        assertFalse(CollectionRules.rewriteNote(note("x"), "phone", "server"));
    }

    @Test public void heldIdsResolveThroughAliases() throws Exception {
        JSONArray aliases = CollectionRules.remember(new JSONArray(), "p1", "s1");
        aliases = CollectionRules.remember(aliases, "s1", "s2");
        assertEquals("s2", CollectionRules.resolve(aliases, "p1"));
        assertEquals("s2", CollectionRules.resolve(aliases, "s2"));
        assertEquals("zz", CollectionRules.resolve(aliases, "zz"));
        assertNull(CollectionRules.resolve(aliases, null));
        JSONArray loop = CollectionRules.remember(CollectionRules.remember(new JSONArray(), "a", "b"), "b", "a");
        assertNotNull(CollectionRules.resolve(loop, "a"));   // never spins
        for (int i = 0; i < 150; i++) aliases = CollectionRules.remember(aliases, "x" + i, "y" + i);
        assertEquals(CollectionRules.MAX_ALIASES, aliases.length());
        assertEquals("y149", CollectionRules.resolve(aliases, "x149"));
    }

    @Test public void changedNamesNeedNewSearchWords() throws Exception {
        JSONArray before = new JSONArray().put(collection("a", "Goa trip")).put(collection("b", "Pasta"))
                .put(collection("c", "Gone"));
        JSONArray after = new JSONArray().put(collection("a", "Goa 2027")).put(collection("b", "Pasta"))
                .put(collection("d", "New"));
        assertEquals(new HashSet<>(Arrays.asList("a", "c", "d")), CollectionRules.changedNames(before, after));
        assertTrue(CollectionRules.changedNames(after, after).isEmpty());
    }

    /**
     * The whole story: a collection made offline, the same name already made on the website.
     * The pulled list gets the waiting create on top until the push; the push's answer then
     * moves the phone to the server's collection.
     */
    @Test public void offlineCreateMergedIntoTheWebsitesCollection() throws Exception {
        JSONObject create = args("phone").put("name", CollectionRules.cleanName("goa trip"));
        JSONArray local = CollectionRules.applyToList(new JSONArray(), "collection_create", create);
        JSONObject save = CollectionRules.applyToNote(note(), "collection_add", args("phone"));
        // A pull lands before the push: the server's list, with the waiting create on top.
        JSONArray pulled = new JSONArray().put(collection("server", "Goa trips"));
        JSONArray shown = CollectionRules.applyToList(pulled, "collection_create", create);
        assertEquals(2, shown.length());
        // The server keeps "Goa trips" and says so; the phone moves to it.
        JSONObject waitingRename = CollectionRules.rewriteOp("collection_rename", args("phone").put("name", "Goa 2027"),
                "phone", "server");
        local = CollectionRules.rewriteList(shown, "phone", "server");
        assertTrue(CollectionRules.rewriteNote(save, "phone", "server"));
        assertEquals(1, local.length());
        assertEquals(Arrays.asList("server"), CollectionRules.ids(save));
        assertEquals("server", waitingRename.getString("collection_id"));
        assertNotNull(CollectionRules.find(local, "Goa trip"));
    }

    private static String repeat(String s, int n) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < n; i++) out.append(s);
        return out.toString();
    }
}
