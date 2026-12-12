package dev.reelsharing.share;

import android.app.AlarmManager;
import android.app.NotificationManager;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.lang.reflect.Field;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** What the chat does on the phone, against the real database, alarms and notifications. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class ChatOnPhoneTest {
    private static final String NOTE = "11111111-1111-4111-8111-111111111111";
    private static final String CHAT = "22222222-2222-4222-8222-222222222222";
    private static final long HOUR = 3600_000L;

    private Context context;
    private Vault vault;
    private ChatStore store;

    @Before public void fresh() throws Exception {
        context = RuntimeEnvironment.getApplication();
        // Both are kept for the life of the app; each test is a new app.
        for (Class<?> one : new Class<?>[]{Vault.class, VaultDb.class}) {
            Field instance = one.getDeclaredField("instance");
            instance.setAccessible(true);
            instance.set(null, null);
        }
        vault = Vault.get(context);
        store = new ChatStore(context);
    }

    private void save(JSONObject note) {
        android.content.ContentValues row = new android.content.ContentValues();
        row.put("id", note.optString("id"));
        row.put("created_at", 1L);
        row.put("search", Vault.searchText(note));
        row.put("json", note.toString());
        VaultDb.get(context).getWritableDatabase().insertWithOnConflict("notes", null, row, SQLiteDatabase.CONFLICT_REPLACE);
    }

    private static JSONObject note() throws Exception {
        return new JSONObject().put("id", NOTE).put("title", "Shadow Slave flaws").put("status", "done")
                .put("user_state", "opened").put("next_actions", new JSONArray());
    }

    private static JSONObject action(String id, String type, JSONObject args) throws Exception {
        return new JSONObject().put("id", id).put("type", type).put("note_id", NOTE).put("args", args).put("label", type);
    }

    private static JSONObject answer(JSONObject... actions) throws Exception {
        JSONArray list = new JSONArray();
        for (JSONObject a : actions) list.put(a);
        return new JSONObject().put("id", "answer-1").put("chat_id", CHAT).put("role", "assistant").put("reply_to", "question-1")
                .put("text", "Done.").put("created_at", "2026-12-13T10:00:00Z").put("data", new JSONObject().put("actions", list));
    }

    private int waiting(String type) {
        JSONArray ops = vault.pendingOps(200);
        int n = 0;
        for (int i = 0; i < ops.length(); i++) if (type.equals(ops.optJSONObject(i).optString("type"))) n++;
        return n;
    }

    @Test public void anAnswersActionsHappenOnceHoweverOftenItArrives() throws Exception {
        save(note());
        store.addQuestion("question-1", CHAT, "add a to-do", new JSONObject());
        assertEquals(ChatStore.ASKING, store.message("question-1").state);
        JSONObject answer = answer(action("a1", "action_add", new JSONObject().put("action_id", "todo1").put("text", "Read chapter 1")));
        store.answered("question-1", answer);
        store.answered("question-1", answer);
        assertFalse(store.merge(CHAT, new JSONArray().put(answer)));
        assertEquals(1, vault.note(NOTE).getJSONArray("next_actions").length());
        assertEquals(1, waiting("action_add"));
        assertEquals("", store.message("question-1").state);
        assertEquals(2, store.messages(CHAT).size());
        assertTrue(store.messages(CHAT).get(0).mine());
    }

    @Test public void theServersCopyWaitsForTheQuestionBeingAsked() throws Exception {
        // The line dropped: the server has the answer, the phone hasn't carried out its actions.
        save(note());
        store.addQuestion("question-1", CHAT, "archive it", new JSONObject());
        JSONObject answer = answer(action("a1", "state", new JSONObject().put("user_state", "archived")));
        assertFalse(store.merge(CHAT, new JSONArray().put(answer)));
        store.answered("question-1", answer);
        assertEquals("archived", vault.note(NOTE).optString("user_state"));
    }

    @Test public void anotherPhonesAnswersAreShownButNotDoneAgain() throws Exception {
        save(note());
        JSONObject question = new JSONObject().put("id", "question-1").put("role", "user").put("text", "archive it")
                .put("created_at", "2026-12-13T09:59:00Z");
        JSONObject answer = answer(action("a1", "state", new JSONObject().put("user_state", "archived")));
        assertTrue(store.merge(CHAT, new JSONArray().put(question).put(answer)));
        assertEquals("opened", vault.note(NOTE).optString("user_state"));
        assertEquals(0, vault.pending());
        assertEquals("archive it", store.chats().get(0).title);
    }

    @Test public void everyActionCanBeUndone() throws Exception {
        long before = System.currentTimeMillis() + 5 * HOUR;
        long asked = System.currentTimeMillis() + 2 * HOUR;
        save(note().put("remind_at", Times.iso(before))
                .put("next_actions", new JSONArray().put(new JSONObject().put("id", "old").put("text", "Watch").put("done", false))));
        JSONObject[] actions = {
                action("a1", "action_add", new JSONObject().put("action_id", "todo1").put("text", "Read")),
                action("a2", "action_done", new JSONObject().put("action_id", "old").put("done", true)),
                action("a3", "remind", new JSONObject().put("remind_at", Times.iso(asked))),
                action("a4", "collection_add", new JSONObject().put("name", "Novels")),
                action("a5", "state", new JSONObject().put("user_state", "archived"))};
        store.addQuestion("question-1", CHAT, "do it all", new JSONObject());
        store.answered("question-1", answer(actions));
        JSONObject changed = vault.note(NOTE);
        assertEquals(2, changed.getJSONArray("next_actions").length());
        assertEquals(asked, Times.parse(changed.optString("remind_at")));
        assertEquals("archived", changed.optString("user_state"));
        assertEquals(1, vault.collections().length());

        ChatStore.Message m = store.message("answer-1");
        for (int i = actions.length - 1; i >= 0; i--) {
            JSONObject outcome = m.applied.getJSONObject(actions[i].optString("id"));
            assertEquals(ChatActions.DONE, outcome.optString("s"));
            ChatActions.undo(vault, null, actions[i], outcome);
        }
        JSONObject back = vault.note(NOTE);
        assertEquals(1, back.getJSONArray("next_actions").length());
        assertFalse(back.getJSONArray("next_actions").getJSONObject(0).optBoolean("done"));
        assertEquals(before, Times.parse(back.optString("remind_at")));
        assertEquals("opened", back.optString("user_state"));
        assertEquals("the collection it made is gone again", 0, vault.collections().length());
    }

    @Test public void aCollectionThatWasThereStaysAfterUndo() throws Exception {
        save(note());
        String id = vault.createCollection("Novels");
        JSONObject add = action("a1", "collection_add", new JSONObject().put("name", "novels"));
        JSONObject outcome = ChatActions.apply(vault, add);
        assertTrue(Vault.collectionIds(vault.note(NOTE)).contains(id));
        ChatActions.undo(vault, null, add, outcome);
        assertEquals(1, vault.collections().length());
        assertTrue(Vault.collectionIds(vault.note(NOTE)).isEmpty());
    }

    @Test public void deleteOnlyAsks() throws Exception {
        save(note());
        assertEquals(ChatActions.ASK, ChatActions.apply(vault, action("a1", "delete", new JSONObject())).optString("s"));
        assertNotNull(vault.note(NOTE));
        assertEquals(0, vault.pending());
        // An action from a newer server does nothing, and says so.
        assertEquals(ChatActions.FAILED, ChatActions.apply(vault, action("a1", "share", new JSONObject())).optString("s"));
    }

    @Test public void signingOutTakesTheChatsAlong() throws Exception {
        save(note());
        store.addQuestion("question-1", CHAT, "archive it", new JSONObject());
        vault.clear();
        // The answer arrives after the user left: nobody's vault is touched.
        store.answered("question-1", answer(action("a1", "state", new JSONObject().put("user_state", "archived"))));
        assertTrue(store.chats().isEmpty());
        assertEquals(0, vault.pending());
    }

    @Test public void aFailedQuestionKeepsItsReason() throws Exception {
        store.addQuestion("question-1", CHAT, "hello", new JSONObject().put("note_id", NOTE));
        store.setState("question-1", ChatStore.FAILED, new JSONObject().put("code", "no_key"));
        assertEquals("no_key", store.message("question-1").data.getJSONObject("why").optString("code"));
        store.setState("question-1", ChatStore.ASKING, null);
        assertFalse(store.message("question-1").data.has("why"));
        assertEquals(NOTE, store.message("question-1").data.optString("note_id"));
    }

    @Test public void searchWithoutAiPutsTheBestMatchFirst() throws Exception {
        save(note());
        save(note().put("id", "other").put("title", "Shadow puppets"));
        JSONArray found = vault.searchAny("the flaws in the shadow slave reel", 5);
        assertEquals(2, found.length());
        assertEquals(NOTE, found.getJSONObject(0).optString("id"));
        assertEquals(0, vault.searchAny("show me all reels", 5).length());
    }

    @Test public void remindersNotifyOnceAndTheNextOneIsArmed() throws Exception {
        long next = System.currentTimeMillis() + 3 * HOUR;
        save(note().put("remind_at", Times.iso(System.currentTimeMillis() - HOUR)));
        save(note().put("id", "next").put("remind_at", Times.iso(next)));
        save(note().put("id", "later").put("remind_at", Times.iso(next + HOUR)));
        save(note().put("id", "finished").put("user_state", "done").put("remind_at", Times.iso(next - HOUR)));
        save(note().put("id", "ancient").put("remind_at", "2026-01-01T09:00:00Z"));
        save(note().put("id", "none").put("remind_at", JSONObject.NULL));
        Reminders.arm(context);
        NotificationManager notifications = context.getSystemService(NotificationManager.class);
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        assertEquals(1, shadowOf(notifications).size());
        assertEquals(1, shadowOf(alarms).getScheduledAlarms().size());
        assertEquals(next, shadowOf(alarms).getNextScheduledAlarm().triggerAtTime);

        notifications.cancelAll();
        Reminders.arm(context);
        assertEquals("shown once", 0, shadowOf(notifications).size());

        // Moved: it counts as a new reminder, and it's now the next one.
        vault.setReminder(NOTE, next - 2 * HOUR);
        assertEquals(next - 2 * HOUR, shadowOf(alarms).getNextScheduledAlarm().triggerAtTime);
        assertEquals(1, waiting("remind"));
        for (String id : new String[]{NOTE, "next", "later"}) vault.setReminder(id, -1);
        assertTrue(shadowOf(alarms).getScheduledAlarms().isEmpty());
        assertTrue(vault.note(NOTE).isNull("remind_at"));

        save(note().put("id", "due").put("remind_at", Times.iso(System.currentTimeMillis() - HOUR)));
        Reminders.arm(context);
        assertEquals(1, shadowOf(notifications).size());
        vault.setReminder("due", -1);
        assertEquals("removed, so its notification goes", 0, shadowOf(notifications).size());
    }

    @Test public void updatingTheAppKeepsChangesThatArentUploadedYet() throws Exception {
        Context app = context;
        VaultDb.get(app).close();
        File file = app.getDatabasePath("vault.db");
        assertTrue(SQLiteDatabase.deleteDatabase(file) || !file.exists());
        SQLiteDatabase old = SQLiteDatabase.openOrCreateDatabase(file, null);
        old.execSQL("CREATE TABLE notes (id TEXT PRIMARY KEY, created_at INTEGER NOT NULL, updated_at TEXT,"
                + " search TEXT NOT NULL DEFAULT '', json TEXT NOT NULL)");
        old.execSQL("CREATE TABLE outbox (seq INTEGER PRIMARY KEY AUTOINCREMENT, op_id TEXT NOT NULL UNIQUE, type TEXT NOT NULL,"
                + " note_id TEXT NOT NULL, args TEXT NOT NULL DEFAULT '{}', at TEXT NOT NULL, attempts INTEGER NOT NULL DEFAULT 0)");
        old.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT)");
        old.execSQL("INSERT INTO meta VALUES ('cursor', 'c1'), ('synced_at', '5')");
        old.execSQL("INSERT INTO outbox (op_id, type, note_id, at) VALUES ('op1', 'delete', 'x', '2026-12-13T00:00:00Z')");
        old.setVersion(1);
        old.close();
        fresh();
        assertEquals(1, vault.pending());
        assertEquals(5, vault.syncedAt());
        assertTrue(vault.ready());
        store.addQuestion("question-1", CHAT, "works?", new JSONObject());
        assertEquals(1, store.chats().size());
        try (android.database.Cursor c = VaultDb.get(app).getReadableDatabase()
                .rawQuery("SELECT COUNT(*) FROM meta WHERE key = 'cursor'", null)) {
            assertTrue(c.moveToFirst());
            assertEquals("everything is downloaded once more, with topics", 0, c.getInt(0));
        }
    }
}
