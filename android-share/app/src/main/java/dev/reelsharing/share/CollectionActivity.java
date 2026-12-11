package dev.reelsharing.share;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Map;

/** One collection: its saves, newest first. Reads only from the phone's vault. */
public final class CollectionActivity extends Activity {
    private static final String EXTRA_ID = "collection_id";

    private Screen screen;
    private String collectionId;

    static void open(Context context, String collectionId) {
        context.startActivity(new Intent(context, CollectionActivity.class).putExtra(EXTRA_ID, collectionId));
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        screen = new Screen(this);
        collectionId = getIntent().getStringExtra(EXTRA_ID);
        if (collectionId == null) {
            finish();
            return;
        }
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        if (screen != null && collectionId != null) render();   // back from a save: ticks, removals
    }

    private void render() {
        Vault vault = Vault.get(this);
        JSONObject collection = vault.collection(collectionId);
        if (collection == null) {
            finish();   // deleted (here, on the web, or by a sync)
            return;
        }
        int scrollY = screen.scroll.getScrollY();
        screen.clear();
        screen.add(topBar(collection), 0);

        String emoji = collection.isNull("emoji") ? "" : collection.optString("emoji", "");
        if (!emoji.isEmpty()) screen.add(Sheet.text(this, emoji, 40, Sheet.TEXT, Sheet.BODY), 22);
        screen.add(Sheet.text(this, collection.optString("name"), 32, Sheet.TEXT, Sheet.HEAD), emoji.isEmpty() ? 26 : 4);
        String about = collection.isNull("description") ? "" : collection.optString("description", "");
        if (!about.isEmpty()) screen.add(Sheet.text(this, about, 15, Sheet.MUTED, Sheet.BODY), 8);

        JSONArray saves = vault.notesIn(collectionId);
        TextView count = Sheet.text(this, saves.length() + (saves.length() == 1 ? " SAVE" : " SAVES")
                + ("user".equals(collection.optString("source")) ? "  ·  MADE BY YOU" : "  ·  MADE BY AI"),
                11, Sheet.MUTED, Sheet.MONO);
        count.setLetterSpacing(0.1f);
        screen.add(count, 12);

        LinearLayout list = Sheet.column(this, 10);
        Map<String, String> names = SaveRows.names(vault);
        for (int i = 0; i < saves.length(); i++) {
            JSONObject note = saves.optJSONObject(i);
            if (note != null) list.addView(SaveRows.row(this, note, names, this::render));
        }
        if (list.getChildCount() == 0) {
            screen.add(Sheet.text(this, "Nothing in here yet. Open a save and tap + Collection to add it.",
                    14, Sheet.MUTED, Sheet.BODY), 22);
        } else {
            screen.add(list, 22);
        }
        screen.scroll.post(() -> screen.scroll.scrollTo(0, scrollY));
    }

    private View topBar(JSONObject collection) {
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = Sheet.text(this, "←  VAULT", 12, Sheet.TEXT, Sheet.MONO);
        back.setLetterSpacing(0.12f);
        back.setPadding(0, Sheet.px(this, 10), Sheet.px(this, 20), Sheet.px(this, 10));
        back.setContentDescription("Back to your vault");
        back.setOnClickListener(v -> finish());
        bar.addView(back, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView rename = Sheet.text(this, "RENAME", 11, Sheet.MUTED, Sheet.MONO);
        rename.setPadding(Sheet.px(this, 12), Sheet.px(this, 10), Sheet.px(this, 12), Sheet.px(this, 10));
        rename.setOnClickListener(v -> rename(collection));
        bar.addView(rename);
        TextView delete = Sheet.text(this, "DELETE", 11, Sheet.SIGNAL, Sheet.MONO);
        delete.setPadding(Sheet.px(this, 12), Sheet.px(this, 10), 0, Sheet.px(this, 10));
        delete.setOnClickListener(v -> delete(collection));
        bar.addView(delete);
        return bar;
    }

    private void rename(JSONObject collection) {
        EditText name = CollectionViews.input(this, "New name");
        name.setText(collection.optString("name"));
        name.setSelection(name.getText().length());
        Runnable save = () -> {
            String typed = name.getText().toString().trim();
            if (typed.isEmpty()) return;
            if (!Vault.get(this).renameCollection(collectionId, typed)) {
                Toast.makeText(this, "You already have a collection with that name.", Toast.LENGTH_SHORT).show();
                return;
            }
            render();
        };
        name.setOnEditorActionListener((v, id, event) -> {
            save.run();
            return false;
        });
        new Sheet(this).sticker("Rename", Sheet.SIGNAL)
                .title("Rename this collection")
                .view(name)
                .primary("Save", save)
                .link("Cancel", () -> { })
                .create().show();
    }

    private void delete(JSONObject collection) {
        new Sheet(this).sticker("Delete", Sheet.SIGNAL)
                .title("Delete “" + collection.optString("name") + "”?")
                .message("Only the collection goes. Every save in it stays in your vault.")
                .primary("Delete collection", () -> {
                    Vault.get(this).deleteCollection(collectionId);
                    Toast.makeText(this, "Collection deleted", Toast.LENGTH_SHORT).show();
                    finish();
                })
                .secondary("Keep it", () -> { })
                .create().show();
    }
}
