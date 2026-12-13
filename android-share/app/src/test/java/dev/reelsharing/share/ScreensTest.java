package dev.reelsharing.share;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.time.Duration;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/**
 * Opens screens with a made-up vault and draws them into app/build/screens, which CI keeps as
 * "android-screens". Fails when a screen doesn't open; how it looks is for a person to judge.
 */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 34, qualifiers = "w411dp-h911dp-night-420dpi")
public final class ScreensTest {
    private static final long HOUR = 3600_000L;
    private static final String[][] REELS = {
            {"Grid reveal in pure CSS", "Web design", "Animation"}, {"Why this landing page converts", "Web design", "Marketing"},
            {"Scroll effects without a library", "Web design", "Animation"}, {"A type scale that always works", "Web design", "Typography"},
            {"The queen sacrifice nobody saw", "Chess"}, {"Three openings for beginners", "Chess"},
            {"Crispy paneer in 15 minutes", "Recipes", "Indian food"}, {"One-pan noodles", "Recipes"},
            {"Hidden beach near Gokarna", "Travel", "India"}, {"Packing for a week in one bag", "Travel"},
            {"Neon movement tricks", "Valorant", "Esports"}, {"Five books on focus", "Books"}};

    private Context context;

    @Before public void fresh() throws Exception {
        context = RuntimeEnvironment.getApplication();
        for (Class<?> one : new Class<?>[]{Vault.class, VaultDb.class}) {
            Field instance = one.getDeclaredField("instance");
            instance.setAccessible(true);
            instance.set(null, null);
        }
        Vault.get(context);
        long now = System.currentTimeMillis();
        for (int i = 0; i < REELS.length; i++) {
            JSONArray topics = new JSONArray();
            for (int t = 1; t < REELS[i].length; t++) topics.put(new JSONObject().put("topics", new JSONObject().put("name", REELS[i][t])));
            long at = now - (i * 31L + 3) * HOUR;
            JSONObject note = new JSONObject().put("id", "00000000-0000-4000-8000-0000000000" + (10 + i)).put("title", REELS[i][0])
                    .put("status", "done").put("platform", "instagram").put("summary", "A short made-up summary of this reel.")
                    .put("user_state", i % 4 == 0 ? "done" : i % 3 == 0 ? "new" : "opened").put("note_topics", topics)
                    .put("created_at", Times.iso(at)).put("updated_at", Times.iso(at)).put("duration_seconds", 45 + i * 11)
                    .put("next_actions", new JSONArray().put(new JSONObject().put("id", "a" + i).put("text", "Try it this week").put("done", false)));
            ContentValues row = new ContentValues();
            row.put("id", note.optString("id"));
            row.put("created_at", at);
            row.put("search", Vault.searchText(note));
            row.put("json", note.toString());
            VaultDb.get(context).getWritableDatabase().insertWithOnConflict("notes", null, row, SQLiteDatabase.CONFLICT_REPLACE);
        }
    }

    @Test public void whatYoureInto() throws Exception {
        draw(open(ProfileActivity.class), "profile-map");
    }

    @Test public void everyTab() throws Exception {
        MainActivity main = open(MainActivity.class);
        Vault vault = Vault.get(context);
        for (String[] f : new String[][]{{"notes", null}, {"recap", null}, {"collections", null}}) {
            Field field = MainActivity.class.getDeclaredField(f[0]);
            field.setAccessible(true);
            field.set(main, f[0].equals("notes") ? vault.notes() : f[0].equals("recap") ? vault.recap() : vault.collections());
        }
        for (String tab : new String[]{Nav.HOME, Nav.SAVES, Nav.ASK}) {
            main.show(tab);
            settle();
            draw(main, "tab-" + tab);
        }
        Look.setColumns(context, 2);
        main.show(Nav.SAVES);
        settle();
        draw(main, "saves-2-across");
        Look.setColumns(context, 0);
        main.show(Nav.SAVES);
        settle();
        draw(main, "saves-list");
        Look.setColumns(context, 3);
        main.show(Nav.SAVES);
        settle();
        View select = described(main.getWindow().getDecorView(), "Select saves");
        assertNotNull(select);
        select.performClick();
        settle();
        View cover = described(main.getWindow().getDecorView(), "Why this landing page converts");
        assertNotNull(cover);
        cover.performClick();
        settle();
        assertNotNull("picked", described(main.getWindow().getDecorView(), "Why this landing page converts. Picked"));
        draw(main, "saves-select");
        Field grid = MainActivity.class.getDeclaredField("grid");
        grid.setAccessible(true);
        main.onBackPressed();   // stops picking
        settle();
        SavesGrid.peek(main, vault.notes().getJSONObject(0), (SavesGrid.Host) grid.get(main));
        settle();
        drawView(org.robolectric.shadows.ShadowDialog.getLatestDialog().getWindow().getDecorView(), "saves-peek");
        org.robolectric.shadows.ShadowDialog.getLatestDialog().dismiss();
        main.show(Nav.HOME);
        settle();
        assertNotNull("the pile is on Home, unopened saves first", described(main.getWindow().getDecorView(), "A type scale that always works. Never opened"));
        assertNull("saves already done stay out of the pile", described(main.getWindow().getDecorView(), "Grid reveal in pure CSS. "));
        MenuSheet.show(main);
        settle();
        android.app.Dialog menu = org.robolectric.shadows.ShadowDialog.getLatestDialog();
        assertTrue(menu.isShowing());
        drawView(menu.getWindow().getDecorView(), "menu");
    }

    @Test public void youTab() throws Exception {
        ProfileActivity you = Robolectric.buildActivity(ProfileActivity.class,
                new Intent(context, ProfileActivity.class).putExtra(ProfileActivity.EXTRA_TAB, true)).setup().get();
        settle();
        draw(you, "tab-you");
    }

    @Test public void settingsAndTodos() throws Exception {
        draw(open(SettingsActivity.class), "settings");
        TodosActivity todos = open(TodosActivity.class);
        draw(todos, "todos");
        Look.setColour(context, "Green");
        draw(open(SettingsActivity.class), "settings-green");
        Look.clear(context);
    }

    @Test public void signingIn() throws Exception {
        SettingsActivity host = open(SettingsActivity.class);   // any activity: the sign-in screen is one view
        for (boolean busy : new boolean[]{false, true}) {
            android.widget.FrameLayout box = new android.widget.FrameLayout(host);
            View hello = SignInView.make(host, 2200, busy, v -> { });
            box.addView(hello, new android.widget.FrameLayout.LayoutParams(1080, 2200));
            host.setContentView(box);   // on screen: the strip starts falling once it's attached
            org.robolectric.shadows.ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS);   // the strip has landed
            box.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2200, View.MeasureSpec.EXACTLY));
            box.layout(0, 0, 1080, 2200);
            drawView(box, busy ? "signin-busy" : "signin");
            assertEquals(!busy, hasText(hello, "Continue with Google"));
            assertEquals(busy, hasText(hello, "Getting your saves"));
        }
        assertEquals("the nonce's hash, as Google and Supabase compute it",
                "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824", GoogleSignIn.sha256("hello"));
    }

    private static boolean hasText(View root, String text) {
        java.util.ArrayList<View> found = new java.util.ArrayList<>();
        root.findViewsWithText(found, text, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        return !found.isEmpty();
    }

    @Test public void everyWrappedCard() throws Exception {
        WrappedActivity wrapped = open(WrappedActivity.class);
        assertFalse("12 saves are enough", wrapped.isFinishing());
        int cards = 0;
        while (!wrapped.isFinishing() && cards < 20) {
            draw(wrapped, String.format("wrapped-%02d", ++cards));
            View stage = described(wrapped.getWindow().getDecorView(), "Card " + cards + " of ");
            assertNotNull("card " + cards, stage);
            long t = android.os.SystemClock.uptimeMillis();
            for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
                MotionEvent e = MotionEvent.obtain(t, t, action, stage.getWidth() * 0.9f, 300, 0);
                stage.dispatchTouchEvent(e);
                e.recycle();
            }
            settle();
        }
        assertTrue(cards + " cards", cards >= 7 && cards <= 8);
    }

    private <A extends Activity> A open(Class<A> screen) {
        A activity = Robolectric.buildActivity(screen, new Intent(context, screen)).setup().get();
        settle();
        return activity;
    }

    /** Let animations and posted work finish. */
    private static void settle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2));
    }

    private static View described(View view, String start) {
        CharSequence said = view.getContentDescription();
        if (said != null && said.toString().startsWith(start)) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View hit = described(group.getChildAt(i), start);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    private static void draw(Activity activity, String name) throws Exception {
        drawView(activity.getWindow().getDecorView(), name);
    }

    private static void drawView(View root, String name) throws Exception {
        assertTrue("laid out", root.getWidth() > 0 && root.getHeight() > 0);
        Bitmap picture = Bitmap.createBitmap(root.getWidth(), root.getHeight(), Bitmap.Config.ARGB_8888);
        root.draw(new Canvas(picture));
        File file = new File("build/screens", name + ".png");
        assertTrue(file.getParentFile().isDirectory() || file.getParentFile().mkdirs());
        try (FileOutputStream out = new FileOutputStream(file)) {
            picture.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }
}
