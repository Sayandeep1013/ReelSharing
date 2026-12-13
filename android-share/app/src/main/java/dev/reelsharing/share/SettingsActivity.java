package dev.reelsharing.share;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Settings: look and feel, swipes, notifications, AI, your saves, the app. Kept on the phone (Look). */
public final class SettingsActivity extends Activity {
    private static final int SAVE_COPY = 41;

    private Screen screen;
    private ReelClient client;
    private boolean syncing;
    private String syncNote;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        client = new ReelClient(getApplicationContext());
        screen = new Screen(this, Headers.titled(this, "Settings"), null);
    }

    @Override protected void onResume() {
        super.onResume();
        render();
    }

    @Override protected void onDestroy() {
        Dialogs.closeAll(this);
        super.onDestroy();
    }

    private void render() {
        int y = screen.scroll.getScrollY();
        screen.clear();

        heading("Look and feel", 8);
        LinearLayout look = Rows.list(this);
        look.addView(Rows.box(this, "Colour", swatches()));
        look.addView(Rows.box(this, "Open the app on", Rows.segments(this, Look.STARTS, Look.start(this),
                v -> { Look.set(this, "start", v); render(); })));
        look.addView(Rows.toggle(this, "vibrate", "Vibrate on swipes", null, Look.vibrate(this),
                on -> Look.setOn(this, "vibrate", on)));
        screen.add(look, 0);

        heading("Swiping a to-do", 26);
        LinearLayout swipes = Rows.list(this);
        swipes.addView(Rows.box(this, "Right", Rows.segments(this, Look.RIGHT, Look.right(this),
                v -> { Look.set(this, "right", v); render(); })));
        swipes.addView(Rows.box(this, "Left", Rows.segments(this, Look.LEFT, Look.left(this),
                v -> { Look.set(this, "left", v); render(); })));
        screen.add(swipes, 0);

        heading("Notifications", 26);
        LinearLayout notes = Rows.list(this);
        notes.addView(Rows.toggle(this, "circle-check", "When a save is ready", null, Look.notifyReady(this),
                on -> Look.setOn(this, "ready", on)));
        notes.addView(Rows.toggle(this, "bell", "Reminders", null, Look.notifyReminders(this),
                on -> { Look.setOn(this, "reminders", on); Reminders.arm(getApplicationContext()); }));
        notes.addView(Rows.toggle(this, "sunrise", "Sunday pick", "One forgotten save a week", Look.sundayPick(this),
                on -> Look.setOn(this, "sunday", on)));
        screen.add(notes, 0);

        heading("AI", 26);
        LinearLayout ai = Rows.list(this);
        ai.addView(Rows.link(this, "key-round", "AI keys", null, null, v -> KeysActivity.open(this)));
        ai.addView(Rows.link(this, "sliders-horizontal", "Who answers in chat", null, "Automatic",
                v -> startActivity(new Intent(this, ChatSettingsActivity.class))));
        ai.addView(Rows.link(this, "brain", "What I know about you", null, null,
                v -> startActivity(new Intent(this, MemoryActivity.class))));
        screen.add(ai, 0);

        heading("Your saves", 26);
        LinearLayout saves = Rows.list(this);
        saves.addView(Rows.item(this, "refresh-cw", "Sync now", syncLine(), null, v -> syncNow()));
        saves.addView(Rows.item(this, "download", "Save a copy", "All your saves in one file", null, v -> saveCopy()));
        long covers = Images.size(this);
        saves.addView(Rows.item(this, "hard-drive", "Clear stored covers",
                megabytes(covers) + ". They load again when you look.", null, v -> {
                    Images.clear(getApplicationContext());
                    Toast.makeText(this, "Covers cleared", Toast.LENGTH_SHORT).show();
                    render();
                }));
        screen.add(saves, 0);

        heading("App", 26);
        LinearLayout app = Rows.list(this);
        app.addView(Rows.link(this, "smartphone", "Updates", UpdateNotice.available(this) ? "A new version is ready" : null,
                BuildConfig.VERSION_NAME, v -> startActivity(new Intent(this, UpdateActivity.class))));
        app.addView(Rows.link(this, "external-link", "Open on the web", null, null,
                v -> Tabs.open(this, ReelClient.WEB + "/dashboard")));
        if (client.hasSession()) app.addView(Rows.item(this, "log-out", "Sign out", null, null, v -> confirmSignOut()));
        screen.add(app, 0);

        TextView version = Sheet.text(this, "ReelSharing " + BuildConfig.VERSION_NAME, 12, Sheet.MUTED, Sheet.BODY);
        version.setGravity(Gravity.CENTER);
        screen.add(version, 22);
        Scrolls.keep(screen.scroll, y);
    }

    private void heading(String text, int topDp) {
        screen.add(Rows.heading(this, text, 0), topDp);
    }

    /** One round swatch per colour; the picked one has a ring. The app redraws in it at once. */
    private View swatches() {
        LinearLayout row = new LinearLayout(this);
        String current = Look.colourName(this);
        for (int i = 0; i < Look.COLOURS.length; i++) {
            String name = Look.COLOURS[i];
            boolean on = name.equals(current);
            LinearLayout cell = Sheet.column(this, 8);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            View dot = new View(this);
            dot.setBackground(swatch(Look.COLOUR_VALUES[i], on));
            cell.addView(dot, new LinearLayout.LayoutParams(Sheet.px(this, 52), Sheet.px(this, 52)));
            TextView label = Sheet.text(this, name, 12, on ? Sheet.TEXT : Sheet.MUTED, on ? Sheet.BOLD : Sheet.BODY);
            label.setGravity(Gravity.CENTER_HORIZONTAL);
            cell.addView(label);
            cell.setContentDescription(name + (on ? ", picked" : ""));
            cell.setSelected(on);
            cell.setOnClickListener(v -> {
                Rows.buzz(v);
                Look.setColour(this, name);
                render();
            });
            row.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        return row;
    }

    /** A 42 dp dot; the picked one gets a 2 dp ring 3 dp out, the mockup's double shadow. */
    private android.graphics.drawable.Drawable swatch(int colour, boolean on) {
        android.graphics.drawable.GradientDrawable dot = new android.graphics.drawable.GradientDrawable();
        dot.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        dot.setColor(colour);
        int five = Sheet.px(this, 5);
        if (!on) {
            return new android.graphics.drawable.InsetDrawable(dot, five);
        }
        android.graphics.drawable.GradientDrawable ring = new android.graphics.drawable.GradientDrawable();
        ring.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        ring.setColor(Sheet.BG);
        ring.setStroke(Sheet.px(this, 2), Sheet.TEXT);
        android.graphics.drawable.LayerDrawable both = new android.graphics.drawable.LayerDrawable(
                new android.graphics.drawable.Drawable[]{ring, dot});
        both.setLayerInset(1, five, five, five, five);
        return both;
    }

    private String syncLine() {
        if (syncing) return "Syncing…";
        if (syncNote != null) return syncNote;
        long at = Vault.get(this).syncedAt();
        int waiting = Vault.get(this).pending();
        String when = at <= 0 ? "Not synced yet" : "Up to date, " + ago(at);
        return waiting > 0 ? when + ". " + waiting + (waiting == 1 ? " change waiting" : " changes waiting") : when;
    }

    private void syncNow() {
        if (syncing || !client.hasSession()) return;
        syncing = true;
        syncNote = null;
        render();
        ReelClient.FETCH.execute(() -> {
            String note;
            try {
                Vault.get(this).sync(client, false);
                ChatSync.run(getApplicationContext(), client);
                note = null;
            } catch (Exception e) {
                note = "Couldn't reach the server. Your changes wait on this phone.";
            }
            String result = note;
            runOnUiThread(() -> {
                syncing = false;
                syncNote = result;
                if (!isDestroyed()) render();
            });
        });
    }

    private void saveCopy() {
        Intent pick = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/json").putExtra(Intent.EXTRA_TITLE, "reelsharing-saves.json");
        try {
            startActivityForResult(pick, SAVE_COPY);
        } catch (RuntimeException e) {
            Toast.makeText(this, "No app here can keep a file", Toast.LENGTH_SHORT).show();
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != SAVE_COPY || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri target = data.getData();
        ReelClient.IO.execute(() -> {
            boolean ok;
            try (OutputStream out = getContentResolver().openOutputStream(target)) {
                Vault vault = Vault.get(this);
                JSONObject copy = new JSONObject().put("app", "ReelSharing " + BuildConfig.VERSION_NAME)
                        .put("saved_at", Times.iso(System.currentTimeMillis()))
                        .put("saves", vault.notes()).put("collections", vault.collections());
                out.write(copy.toString(2).getBytes(StandardCharsets.UTF_8));
                ok = true;
            } catch (Exception e) {
                ok = false;
            }
            boolean done = ok;
            runOnUiThread(() -> Toast.makeText(this, done ? "Saved a copy" : "Couldn't write the file", Toast.LENGTH_SHORT).show());
        });
    }

    private void confirmSignOut() {
        Dialogs.show(this, new Sheet(this).title("Sign out?")
                .message("Your saves stay in your account. This phone forgets them until you sign in again.")
                .primary("Sign out", () -> ReelClient.IO.execute(() -> {
                    client.signOut();
                    runOnUiThread(() -> {
                        startActivity(new Intent(this, MainActivity.class)
                                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
                        finish();
                    });
                }))
                .secondary("Cancel", () -> { })
                .create());
    }

    private static String megabytes(long bytes) {
        if (bytes < 1024 * 1024) return bytes < 1024 ? "Nothing stored" : (bytes / 1024) + " KB";
        return String.format(Locale.ROOT, "%.0f MB", bytes / (1024.0 * 1024.0));
    }

    private static String ago(long at) {
        long minutes = Math.max(0, (System.currentTimeMillis() - at) / 60_000);
        if (minutes < 1) return "just now";
        if (minutes < 60) return minutes + (minutes == 1 ? " minute ago" : " minutes ago");
        long hours = minutes / 60;
        if (hours < 24) return hours + (hours == 1 ? " hour ago" : " hours ago");
        long days = hours / 24;
        return days + (days == 1 ? " day ago" : " days ago");
    }
}
