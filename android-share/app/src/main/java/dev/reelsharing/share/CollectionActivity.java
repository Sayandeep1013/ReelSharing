package dev.reelsharing.share;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Map;

/**
 * One collection: its saves, newest first. Reads only from the phone's vault, and
 * redraws whenever it comes back to the front, so a rename, delete or merge made
 * elsewhere (another screen, the website, a sync) shows up.
 */
public final class CollectionActivity extends Activity {
    private static final String EXTRA_ID = "collection_id";
    private static final String EXTRA_NAME = "collection_name";

    private Screen screen;
    private String collectionId;
    private String lastName;   // to follow a merge on the server: same name, another id

    static void open(Context context, String collectionId) {
        open(context, collectionId, null);
    }

    static void open(Context context, String collectionId, String name) {
        if (collectionId == null || collectionId.isEmpty()) return;
        context.startActivity(new Intent(context, CollectionActivity.class)
                .putExtra(EXTRA_ID, collectionId).putExtra(EXTRA_NAME, name));
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        screen = new Screen(this);
        collectionId = getIntent().getStringExtra(EXTRA_ID);
        lastName = getIntent().getStringExtra(EXTRA_NAME);
        if (collectionId == null || collectionId.isEmpty()) finish();
        // Drawn in onResume, which always follows.
    }

    @Override protected void onResume() {
        super.onResume();
        if (collectionId != null && !isFinishing()) render();   // back from a save, or after a sync
    }

    @Override protected void onDestroy() {
        Dialogs.closeAll(this);
        super.onDestroy();
    }

    /**
     * The collection as the vault has it now. When its id is gone but a collection with
     * the same name is there, the server merged the phone's copy into it: follow that one.
     */
    private JSONObject current() {
        Vault vault = Vault.get(this);
        JSONObject collection = vault.collection(collectionId);
        if (collection != null || lastName == null || lastName.isEmpty()) return collection;
        JSONArray all = vault.collections();
        for (int i = 0; i < all.length(); i++) {
            JSONObject other = all.optJSONObject(i);
            String id = other == null ? "" : other.optString("id");
            if (!id.isEmpty() && Vault.sameName(lastName, other.optString("name"))) {
                collectionId = id;
                getIntent().putExtra(EXTRA_ID, id);
                return other;
            }
        }
        return null;
    }

    private void render() {
        JSONObject collection = current();
        if (collection == null) {
            // Deleted here, on the web, or by a sync. finish() is safe to reach twice.
            if (!isFinishing()) {
                Toast.makeText(this, "This collection was deleted.", Toast.LENGTH_SHORT).show();
                finish();
            }
            return;
        }
        Vault vault = Vault.get(this);
        lastName = CollectionViews.field(collection, "name");
        int scrollY = screen.scroll.getScrollY();
        screen.clear();
        screen.add(topBar(), 0);

        String emoji = CollectionViews.field(collection, "emoji");
        if (!emoji.isEmpty()) screen.add(Sheet.text(this, emoji, 40, Sheet.TEXT, Sheet.BODY), 22);
        screen.add(Sheet.text(this, CollectionViews.displayName(collection), 32, Sheet.TEXT, Sheet.HEAD),
                emoji.isEmpty() ? 26 : 4);
        String about = CollectionViews.field(collection, "description");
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
        Scrolls.keep(screen.scroll, scrollY);
    }

    private View topBar() {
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
        rename.setOnClickListener(v -> rename());
        bar.addView(rename);
        TextView delete = Sheet.text(this, "DELETE", 11, Sheet.SIGNAL, Sheet.MONO);
        delete.setPadding(Sheet.px(this, 12), Sheet.px(this, 10), 0, Sheet.px(this, 10));
        delete.setOnClickListener(v -> delete());
        bar.addView(delete);
        return bar;
    }

    private void rename() {
        JSONObject collection = current();
        if (collection == null) {
            render();   // went while the screen was open
            return;
        }
        String before = CollectionViews.field(collection, "name");
        EditText name = CollectionViews.input(this, "New name");
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(40)});
        name.setText(before);
        name.setSelection(name.getText().length());
        Dialog[] shown = new Dialog[1];
        boolean[] done = {false};
        Runnable save = () -> {
            if (done[0]) return;
            String typed = Vault.cleanName(name.getText().toString());
            if (typed.isEmpty()) {
                toast("Give it a name.");
                return;
            }
            Vault vault = Vault.get(this);
            if (vault.collection(collectionId) != null && !typed.equals(before)
                    && !vault.renameCollection(collectionId, typed)) {
                toast("You already have a collection with that name.");
                return;
            }
            done[0] = true;
            Dialogs.dismiss(shown[0]);
            render();   // also closes the screen if the collection went meanwhile
        };
        name.setOnEditorActionListener((v, id, event) -> {
            save.run();
            return true;
        });
        Sheet sheet = new Sheet(this).sticker("Rename", Sheet.SIGNAL)
                .title("Rename this collection")
                .view(name)
                .primary("Save", save)
                .link("Cancel", () -> { });
        shown[0] = sheet.create();
        // primary() dismisses before running; keep the sheet open when the name can't be used.
        sheet.button(Sheet.PRIMARY).setOnClickListener(v -> save.run());
        CollectionViews.withKeyboard(shown[0]);
        Dialogs.show(this, shown[0]);
    }

    private void delete() {
        JSONObject collection = current();
        if (collection == null) {
            render();
            return;
        }
        Dialogs.show(this, new Sheet(this).sticker("Delete", Sheet.SIGNAL)
                .title("Delete “" + CollectionViews.displayName(collection) + "”?")
                .message("Only the collection goes. Every save in it stays in your vault.")
                .primary("Delete collection", () -> {
                    Vault vault = Vault.get(this);
                    if (vault.collection(collectionId) != null) vault.deleteCollection(collectionId);
                    toast("Collection deleted");
                    finish();
                })
                .secondary("Keep it", () -> { })
                .create());
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }
}
