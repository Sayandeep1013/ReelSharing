package dev.reelsharing.share;

import android.app.Activity;
import android.app.Dialog;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.format.DateFormat;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Locale;

/** "What I know about you": every fact the chat uses, to add to, correct or delete. */
public final class MemoryActivity extends Activity {
    private static final int MAX = 200;

    private ReelClient client;
    private Screen screen;
    private JSONArray items;
    private boolean working;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        client = new ReelClient(getApplicationContext());
        screen = new Screen(this);
        screen.loading("Opening your list…");
        run(null, null);
    }

    /** Do one change (or none), then show the list as the server has it. */
    private void run(JSONObject change, String failed) {
        if (working) return;
        working = true;
        ReelClient.FETCH.execute(() -> {
            String problem = null;
            JSONArray fresh = null;
            try {
                if (change != null) client.chat(change);
            } catch (ReelClient.ApiError e) {
                problem = e.detail.isEmpty() ? failed : e.detail;
            } catch (Exception e) {
                problem = failed;
            }
            try {
                fresh = client.chat(new JSONObject().put("action", "memory")).optJSONArray("items");
            } catch (Exception e) {
                if (problem == null) problem = "Couldn't load the list. Check your connection.";
            }
            String say = problem;
            JSONArray list = fresh;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                working = false;
                if (list != null) items = list;
                if (say != null && items != null) Toast.makeText(this, say, Toast.LENGTH_LONG).show();
                render();
            });
        });
    }

    private void render() {
        screen.clear();
        screen.add(Headers.back(this, "BACK"), 0);
        screen.add(Sheet.text(this, "What I know about you", 30, Sheet.TEXT, Sheet.HEAD), 18);
        screen.add(Sheet.text(this, "The chat keeps in mind what you tell it, like “I'm vegetarian”. "
                + "It never takes facts about you from a reel.", 15, Sheet.MUTED, Sheet.BODY), 10);
        if (items == null) {
            screen.add(Sheet.text(this, "Couldn't load the list.", 17, Sheet.TEXT, Sheet.BOLD), 24);
            screen.add(Sheet.button(this, "Try again", true, v -> {
                screen.loading("Opening your list…");
                run(null, null);
            }), 14);
            return;
        }
        EditText add = CollectionViews.input(this, "Add something yourself");
        add.setFilters(new InputFilter[]{new InputFilter.LengthFilter(MAX)});
        add.setOnEditorActionListener((v, action, event) -> {
            save(null, add.getText().toString());
            return true;
        });
        screen.add(add, 22);
        screen.add(Sheet.button(this, "Add", true, v -> save(null, add.getText().toString())), 10);

        if (items.length() == 0) {
            screen.add(Sheet.text(this, "Nothing yet.", 15, Sheet.MUTED, Sheet.BODY), 24);
            return;
        }
        LinearLayout list = Sheet.column(this, 8);
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item != null) list.addView(row(item));
        }
        screen.add(list, 24);
        TextView clear = Sheet.text(this, "Forget everything", 14, Sheet.SIGNAL, Sheet.BOLD);
        clear.setPadding(0, Sheet.px(this, 14), 0, Sheet.px(this, 14));
        clear.setOnClickListener(v -> Dialogs.show(this, new Sheet(this).sticker("Delete", Sheet.SIGNAL)
                .title("Forget everything?")
                .message("Everything on this list goes. Your saves and chats stay. This can't be undone.")
                .primary("Forget everything", () -> run(body("memory_clear", null, null), "Couldn't delete. Check your connection."))
                .secondary("Keep them", () -> { }).create()));
        screen.add(clear, 18);
    }

    private View row(JSONObject item) {
        LinearLayout row = new LinearLayout(this);
        row.setPadding(Sheet.px(this, 14), Sheet.px(this, 12), Sheet.px(this, 4), Sheet.px(this, 12));
        row.setBackground(Sheet.shape(Sheet.SURFACE, Sheet.px(this, 12), 0, 0));
        LinearLayout words = Sheet.column(this, 4);
        words.addView(Sheet.text(this, item.optString("text"), 15, Sheet.TEXT, Sheet.BOLD));
        String from = "user".equals(item.optString("source")) ? "ADDED BY YOU" : "FROM A CHAT";
        long until = Times.parse(item.optString("expires_on") + "T12:00:00Z");
        if (until >= 0) {
            from += "  ·  UNTIL " + DateFormat.format("d MMM yyyy", until).toString().toUpperCase(Locale.getDefault());
        }
        words.addView(ChatViews.mono(this, from, Sheet.MUTED));
        row.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView remove = Sheet.text(this, "✕", 16, Sheet.MUTED, Sheet.BOLD);
        remove.setPadding(Sheet.px(this, 14), Sheet.px(this, 6), Sheet.px(this, 14), Sheet.px(this, 6));
        remove.setContentDescription("Forget: " + item.optString("text"));
        remove.setOnClickListener(v ->
                run(body("memory_delete", item.optString("id"), null), "Couldn't delete. Check your connection."));
        row.addView(remove);
        row.setOnClickListener(v -> edit(item));
        return row;
    }

    private void edit(JSONObject item) {
        EditText box = CollectionViews.input(this, "");
        box.setFilters(new InputFilter[]{new InputFilter.LengthFilter(MAX)});
        box.setText(item.optString("text"));
        box.setSelection(box.getText().length());
        Dialog sheet = new Sheet(this).sticker("Change", Sheet.SIGNAL).title("What should I know?").view(box)
                .primary("Save", () -> save(item.optString("id"), box.getText().toString()))
                .secondary("Cancel", () -> { }).create();
        CollectionViews.withKeyboard(sheet);
        Dialogs.show(this, sheet);
    }

    private void save(String id, String text) {
        if (text.trim().isEmpty()) return;
        run(body("memory_save", id, text.trim()), "Couldn't save. Check your connection.");
    }

    private static JSONObject body(String action, String id, String text) {
        try {
            return new JSONObject().put("action", action).put("id", id).put("text", text);   // null leaves a field out
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override protected void onDestroy() {
        Dialogs.closeAll(this);
        super.onDestroy();
    }
}
