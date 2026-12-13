package dev.reelsharing.share;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.util.List;

import static org.junit.Assert.*;

/** Chats on every device, the phone's half: changes made offline wait, the account's changes merge by id. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class ChatSyncTest {
    private static final String A = "aaaaaaaa-0000-4000-8000-000000000001";
    private static final String B = "bbbbbbbb-0000-4000-8000-000000000002";
    private ChatStore store;

    @Before public void fresh() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        for (Class<?> one : new Class<?>[]{Vault.class, VaultDb.class}) {
            Field instance = one.getDeclaredField("instance");
            instance.setAccessible(true);
            instance.set(null, null);
        }
        store = new ChatStore(context);
    }

    private static JSONObject chat(String id, String title, boolean pinned, boolean deleted) throws Exception {
        return new JSONObject().put("id", id).put("title", title).put("pinned", pinned).put("deleted", deleted)
                .put("created_at", "2026-12-12T10:00:00Z").put("updated_at", "2026-12-12T10:00:00Z");
    }

    private static JSONObject message(String id, String chatId, String role, String replyTo, String text, String at) throws Exception {
        return new JSONObject().put("id", id).put("chat_id", chatId).put("role", role).put("reply_to", replyTo == null ? JSONObject.NULL : replyTo)
                .put("text", text).put("data", new JSONObject()).put("created_at", at);
    }

    private static JSONObject page(JSONArray chats, JSONArray messages, String cursor, boolean more) throws Exception {
        return new JSONObject().put("chats", chats).put("messages", messages).put("cursor", cursor).put("more", more);
    }

    @Test public void aChatFromAnotherDeviceArrivesWithItsMessagesAndCursor() throws Exception {
        assertNull(store.cursor());
        boolean changed = store.apply(page(new JSONArray().put(chat(A, "Neon tricks", false, false)),
                new JSONArray().put(message("q1", A, "user", null, "which reel had the neon tricks?", "2026-12-12T10:00:00Z"))
                        .put(message("a1", A, "assistant", "q1", "The Valorant one.", "2026-12-12T10:00:05Z")),
                "812:" + A, false));
        assertTrue(changed);
        assertEquals("812:" + A, store.cursor());
        List<ChatStore.Summary> chats = store.chats();
        assertEquals(1, chats.size());
        assertEquals("its given title wins over the first question", "Neon tricks", chats.get(0).title);
        assertEquals("The Valorant one.", chats.get(0).last);
        assertEquals(2, store.messages(A).size());
        assertFalse("the same page twice changes nothing", store.apply(page(new JSONArray(),
                new JSONArray().put(message("q1", A, "user", null, "which reel had the neon tricks?", "2026-12-12T10:00:00Z")), "812:" + A, false)));
    }

    @Test public void renamePinAndDeleteWorkOfflineAndWaitToBeSent() throws Exception {
        store.apply(page(new JSONArray().put(chat(A, "", false, false)).put(chat(B, "", false, false)),
                new JSONArray().put(message("q1", A, "user", null, "first question", "2026-12-12T10:00:00Z"))
                        .put(message("q2", B, "user", null, "second question", "2026-12-12T11:00:00Z")), "1:" + B, false));
        store.rename(A, "  Chess   openings ");
        store.pin(A, true);
        store.delete(B);

        List<ChatStore.Summary> chats = store.chats();
        assertEquals("deleted at once on this phone", 1, chats.size());
        assertEquals("Chess openings", chats.get(0).title);
        assertTrue(chats.get(0).pinned);
        assertTrue(store.messages(B).isEmpty());

        JSONArray ops = store.pendingOps(100);
        assertEquals(3, ops.length());
        assertEquals("rename", ops.getJSONObject(0).getString("type"));
        assertEquals("Chess openings", ops.getJSONObject(0).getString("title"));
        assertTrue(ops.getJSONObject(1).getBoolean("pinned"));
        assertEquals("delete", ops.getJSONObject(2).getString("type"));

        // The account's older view of A arrives before the ops were sent: this phone keeps its own.
        store.apply(page(new JSONArray().put(chat(A, "", false, false)), new JSONArray(), "2:" + A, false));
        assertEquals("Chess openings", store.chats().get(0).title);

        store.sent(ops.getJSONObject(2).getLong("seq"));
        assertEquals(0, store.pendingOps(100).length());
        store.apply(page(new JSONArray().put(chat(A, "Chess openings", true, false)), new JSONArray(), "3:" + A, false));
        assertEquals("Chess openings", store.chats().get(0).title);
    }

    @Test public void deletedElsewhereGoesHereAndAskingAgainBringsItBack() throws Exception {
        store.apply(page(new JSONArray().put(chat(A, "", false, false)),
                new JSONArray().put(message("q1", A, "user", null, "hello", "2026-12-12T10:00:00Z")), "1:" + A, false));
        store.apply(page(new JSONArray().put(chat(A, "", false, true)), new JSONArray(), "2:" + A, false));
        assertTrue(store.chats().isEmpty());
        assertTrue(store.messages(A).isEmpty());
        assertFalse("its old messages can't come back by themselves", store.apply(page(new JSONArray(),
                new JSONArray().put(message("q1", A, "user", null, "hello", "2026-12-12T10:00:00Z")), "2:" + A, false)));

        store.addQuestion("q9", A, "one more thing", new JSONObject());
        assertEquals(1, store.chats().size());
    }

    @Test public void searchFindsWhatWasSaidAndNames() throws Exception {
        store.apply(page(new JSONArray().put(chat(A, "Trip", false, false)).put(chat(B, "", false, false)),
                new JSONArray().put(message("q1", A, "user", null, "beach near Gokarna", "2026-12-12T10:00:00Z"))
                        .put(message("a1", A, "assistant", "q1", "The hidden beach reel.", "2026-12-12T10:00:03Z"))
                        .put(message("q2", B, "user", null, "paneer 100% crispy", "2026-12-12T11:00:00Z")), "1:" + B, false));
        assertEquals(A, store.search("hidden beach").get(0).id);
        assertEquals(A, store.search("trip").get(0).id);
        assertEquals("every word must match", 0, store.search("beach paneer").size());
        assertEquals("a % is a character, not a wildcard", B, store.search("100%").get(0).id);
        assertEquals(0, store.search("_").size());
    }
}
