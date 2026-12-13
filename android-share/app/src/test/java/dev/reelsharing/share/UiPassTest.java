package dev.reelsharing.share;

import android.app.Activity;
import android.app.NotificationManager;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.List;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** The UI pass: settings kept on the phone, the pile on Home, swiping to-dos, and the quiet notifications. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class UiPassTest {
    private Context context;
    private Vault vault;
    private int[] changes;

    @Before public void fresh() throws Exception {
        context = RuntimeEnvironment.getApplication();
        for (Class<?> one : new Class<?>[]{Vault.class, VaultDb.class}) {
            Field instance = one.getDeclaredField("instance");
            instance.setAccessible(true);
            instance.set(null, null);
        }
        Field order = CardStack.class.getDeclaredField("ORDER");
        order.setAccessible(true);
        ((List<?>) order.get(null)).clear();
        vault = Vault.get(context);
        changes = new int[1];
    }

    private void save(String id, String state, String status, long createdAt, String... todos) throws Exception {
        JSONArray actions = new JSONArray();
        for (int i = 0; i < todos.length; i++) actions.put(new JSONObject().put("id", id + "-a" + i).put("text", todos[i]).put("done", false));
        JSONObject note = new JSONObject().put("id", id).put("title", "Save " + id).put("status", status)
                .put("user_state", state).put("next_actions", actions).put("created_at", Times.iso(createdAt));
        android.content.ContentValues row = new android.content.ContentValues();
        row.put("id", id);
        row.put("created_at", createdAt);
        row.put("search", Vault.searchText(note));
        row.put("json", note.toString());
        VaultDb.get(context).getWritableDatabase().insertWithOnConflict("notes", null, row, SQLiteDatabase.CONFLICT_REPLACE);
    }

    @Test public void settingsHaveSensibleDefaultsAndStick() {
        assertEquals("Orange", Look.colourName(context));
        assertEquals(0xFFFF5A1F, Look.colour(context));
        assertEquals("Home", Look.start(context));
        assertEquals(Look.DONE, Look.right(context));
        assertEquals(Look.REMIND, Look.left(context));
        assertTrue(Look.vibrate(context) && Look.notifyReady(context) && Look.notifyReminders(context));
        assertFalse("the Sunday pick waits until asked for", Look.sundayPick(context));

        Look.setColour(context, "Green");
        assertEquals("the app redraws in it at once", 0xFF9CCB5A, Sheet.SIGNAL);
        Look.setColour(context, "Purple");
        assertEquals("only the offered colours", "Orange", Look.colourName(context));
        Look.set(context, "right", "Shout");
        assertEquals(Look.DONE, Look.right(context));
        Look.setColumns(context, 7);
        assertEquals(3, Look.columns(context));
        Look.clear(context);
        assertEquals(0xFFFF5A1F, Sheet.SIGNAL);
    }

    @Test public void theToDoListCountsOnlySavesStillOpen() throws Exception {
        long now = System.currentTimeMillis();
        save("a", "new", "done", now, "one", "two");
        save("b", "done", "done", now - 1000, "finished save");
        save("c", "opened", "processing", now - 2000, "not read yet");
        save("d", "opened", "done", now - 3000, "three");
        List<Todos.Item> open = Todos.open(vault.notes());
        assertEquals(3, open.size());
        assertEquals("newest save first", "a", open.get(0).noteId());
    }

    @Test public void thePileSkipsDoneSavesAndEachSwipeDoesItsThing() throws Exception {
        long now = System.currentTimeMillis();
        save("seen", "opened", "done", now, "x");
        save("fresh", "new", "done", now - 1000, "y");
        save("over", "done", "done", now - 2000, "z");
        Activity host = Robolectric.buildActivity(Activity.class).setup().get();
        View pile = CardStack.of(host, vault.notes(), () -> changes[0]++);
        assertNotNull(pile);
        FrameLayout deck = (FrameLayout) ((ViewGroup) pile).getChildAt(0);
        assertEquals("two saves still to do", 2, deck.getChildCount());
        View top = deck.getChildAt(deck.getChildCount() - 1);
        assertTrue("never opened comes first", top.getContentDescription().toString().startsWith("Save fresh. Never opened"));

        assertTrue(top.performAccessibilityAction(R.id.card_later, null));
        idle();
        assertEquals("not now changes nothing in the vault", "new", vault.note("fresh").optString("user_state"));
        assertEquals(1, changes[0]);

        View again = CardStack.of(host, vault.notes(), () -> changes[0]++);
        FrameLayout deck2 = (FrameLayout) ((ViewGroup) again).getChildAt(0);
        View next = deck2.getChildAt(deck2.getChildCount() - 1);
        assertTrue("the other one is on top now", next.getContentDescription().toString().startsWith("Save seen."));
        assertTrue(next.performAccessibilityAction(R.id.card_done, null));
        idle();
        assertEquals("done", vault.note("seen").optString("user_state"));
        assertEquals("the change waits to be uploaded", 1, waiting("state"));
        assertNull("nothing left once every save is done",
                CardStack.of(host, filtered("fresh"), () -> { }));
    }

    @Test public void onlyTheBoxOrASwipeFinishesAToDo() throws Exception {
        save("a", "opened", "done", System.currentTimeMillis(), "Try it");
        Activity host = Robolectric.buildActivity(Activity.class).setup().get();
        Todos.Item item = Todos.open(vault.notes()).get(0);
        ViewGroup row = (ViewGroup) TodoRows.row(host, item, () -> changes[0]++);
        View top = row.getChildAt(1);
        assertTrue(top.performAccessibilityAction(R.id.todo_done, null));
        idle();
        assertTrue(vault.note("a").getJSONArray("next_actions").getJSONObject(0).optBoolean("done"));
        assertEquals(1, changes[0]);
    }

    @Test public void readyAndSundayNotifications() throws Exception {
        long now = System.currentTimeMillis();
        save("a", "new", "processing", now);
        Notices.afterSync(context, vault.notes());
        NotificationManager notifications = context.getSystemService(NotificationManager.class);
        assertEquals("still being summarised", 0, shadowOf(notifications).size());
        save("a", "new", "done", now, "Try it");
        Notices.afterSync(context, vault.notes());
        assertEquals(1, shadowOf(notifications).size());
        Notices.afterSync(context, vault.notes());
        assertEquals("said once", 1, shadowOf(notifications).size());

        notifications.cancelAll();
        Look.setOn(context, "ready", false);
        save("b", "new", "processing", now);
        Notices.afterSync(context, vault.notes());
        save("b", "new", "done", now);
        Notices.afterSync(context, vault.notes());
        assertEquals("switched off in Settings", 0, shadowOf(notifications).size());

        save("old", "new", "done", now - 90L * 86_400_000L);
        assertEquals("the oldest save never opened", "old", Notices.forgotten(vault.notes()).optString("id"));
    }

    private JSONArray filtered(String keep) throws Exception {
        JSONArray all = vault.notes(), out = new JSONArray();
        for (int i = 0; i < all.length(); i++) {
            JSONObject n = all.getJSONObject(i);
            if (!n.optString("id").equals(keep)) out.put(n);
        }
        return out;
    }

    private int waiting(String type) {
        JSONArray ops = vault.pendingOps(200);
        int n = 0;
        for (int i = 0; i < ops.length(); i++) if (type.equals(ops.optJSONObject(i).optString("type"))) n++;
        return n;
    }

    private static void idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2));
    }
}
