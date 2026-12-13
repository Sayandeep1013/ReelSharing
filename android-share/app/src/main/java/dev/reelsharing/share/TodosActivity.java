package dev.reelsharing.share;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;

/** Every open to-do, and every reminder, from the phone's vault. Swipe or tick them here. */
public final class TodosActivity extends Activity {
    static final String EXTRA_REMINDERS = "reminders";

    private Screen screen;
    private boolean jumped;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        screen = new Screen(this, Headers.titled(this, getIntent().getBooleanExtra(EXTRA_REMINDERS, false) ? "Reminders" : "To-dos"), null);
        jumped = state != null;
    }

    @Override protected void onResume() {
        super.onResume();
        render();
    }

    @Override protected void onPause() {
        Snack.dismiss();
        super.onPause();
    }

    @Override protected void onDestroy() {
        Dialogs.closeAll(this);
        super.onDestroy();
    }

    private void render() {
        int y = screen.scroll.getScrollY();
        JSONArray notes = Vault.get(this).notes();
        List<Todos.Item> open = Todos.open(notes);
        int done = Todos.done(notes);
        screen.clear();
        android.text.SpannableStringBuilder lead = new android.text.SpannableStringBuilder();
        String loud = open.isEmpty() ? "Nothing left to do." : open.size() + " left.";
        String quiet = done > 0 ? done + " finished." : "Swipe one to start.";
        lead.append(loud).append(' ').append(quiet);
        lead.setSpan(new android.text.style.ForegroundColorSpan(Sheet.MUTED), loud.length() + 1, lead.length(), 0);
        screen.add(Sheet.text(this, lead, 27, Sheet.TEXT, Sheet.HEAD_SEMI), 4);

        // As in the mockup: the to-dos straight under the count, no heading and no hint.
        if (!open.isEmpty()) {
            LinearLayout list = Sheet.column(this, 8);
            for (Todos.Item item : open) list.addView(TodoRows.row(this, item, this::render));
            screen.add(list, 16);
        }
        List<JSONObject> reminded = Todos.reminded(notes);
        View reminders = null;
        if (!reminded.isEmpty()) {
            reminders = Rows.heading(this, "Reminders", 0);
            ((android.widget.TextView) reminders).setTextSize(25);
            screen.add(reminders, 30);
            LinearLayout list = Rows.list(this);
            for (JSONObject note : reminded) {
                long at = Times.parse(note.optString("remind_at", null));
                boolean due = at <= System.currentTimeMillis();
                String id = note.optString("id");
                list.addView(Rows.item(this, "bell", Labels.title(note),
                        (due ? "Was due " : "") + ReminderViews.when(this, at), null, v -> NoteActivity.open(this, id)));
            }
            screen.add(list, 4);
        }
        if (!jumped && reminders != null && getIntent().getBooleanExtra(EXTRA_REMINDERS, false)) {
            jumped = true;
            View target = reminders;
            screen.scroll.post(() -> screen.scroll.scrollTo(0, Math.max(0, target.getTop() - Sheet.px(this, 12))));
        } else {
            Scrolls.keep(screen.scroll, y);
        }
    }
}
