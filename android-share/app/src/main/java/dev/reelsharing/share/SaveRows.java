package dev.reelsharing.share;

import android.app.Activity;
import android.text.TextUtils;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.view.View;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** One save in a list (vault, collection): cover like a film negative, then words. */
final class SaveRows {
    private SaveRows() {}

    /** Collection id → name, built once per list. */
    static Map<String, String> names(Vault vault) {
        return names(vault.collections());
    }

    /** The same from a list already read (the vault screen reads it once per draw). */
    static Map<String, String> names(JSONArray collections) {
        Map<String, String> names = new HashMap<>();
        for (int i = 0; collections != null && i < collections.length(); i++) {
            JSONObject c = collections.optJSONObject(i);
            String name = CollectionViews.field(c, "name");
            if (c != null && !name.isEmpty()) names.put(c.optString("id"), name);
        }
        return names;
    }

    /** The save's first collection, or its category when it has none yet. */
    static String groupName(JSONObject note, Map<String, String> names) {
        for (String id : Vault.collectionIds(note)) {
            String name = names == null ? null : names.get(id);
            if (name != null && !name.isEmpty()) return name;
        }
        // A name the phone doesn't know (deleted or merged elsewhere) falls back to the category.
        return CollectionViews.field(note, "category");
    }

    /** {@code changed} runs after the save is deleted here, or turns out to be gone already. */
    static View row(Activity activity, JSONObject note, Map<String, String> names, Runnable changed) {
        final String id = note.optString("id");
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setPadding(Sheet.px(activity, 9), Sheet.px(activity, 9), Sheet.px(activity, 12), Sheet.px(activity, 9));
        row.setBackground(Sheet.shape(Sheet.SURFACE, Sheet.px(activity, 13), 0, 0));
        row.setOnClickListener(v -> {
            // The list was drawn from the vault; a sync may have deleted the save since.
            if (Vault.get(activity).note(id) == null) {
                Toast.makeText(activity, "This save was deleted.", Toast.LENGTH_SHORT).show();
                changed.run();
                return;
            }
            NoteActivity.open(activity, id);
        });
        row.setOnLongClickListener(v -> {
            if (Vault.get(activity).note(id) == null) {
                changed.run();
                return true;
            }
            NoteActivity.confirmDelete(activity, id, Labels.title(note), changed);
            return true;
        });

        // As in the mockup's list: a 56 x 75 cover, the title, and how many to-dos are left.
        ImageView cover = new ImageView(activity);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(activity, 8), 0, 0));
        cover.setClipToOutline(true);
        cover.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(cover, new LinearLayout.LayoutParams(Sheet.px(activity, 56), Sheet.px(activity, 75)));
        Images.load(cover, Labels.cover(note), Sheet.px(activity, 120));

        LinearLayout words = new LinearLayout(activity);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(Sheet.px(activity, 13), 0, 0, 0);
        TextView titleView = Sheet.text(activity, Labels.title(note), 15, Sheet.TEXT, Sheet.BOLD);
        titleView.setMaxLines(2);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(titleView);
        int left = Labels.openActions(note);
        String sub = Labels.inProgress(note.optString("status")) ? statusLine(note).toString() : left + " to do";
        String group = groupName(note, names);
        if (!group.isEmpty()) sub += "  ·  " + group;
        TextView status = Sheet.text(activity, sub, 12.5f, Sheet.MUTED, Sheet.BODY);
        status.setSingleLine(true);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setPadding(0, Sheet.px(activity, 2), 0, 0);
        words.addView(status);

        row.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if ("done".equals(note.optString("user_state")) || "archived".equals(note.optString("user_state"))) {
            row.setAlpha(0.55f);
        }
        return Motion.pressRow(row);
    }

    /** Grey status line; only the words you should act on (NEW / FAILED / PROCESSING) are orange. */
    static CharSequence statusLine(JSONObject note) {
        String status = note.optString("status");
        if ("failed".equals(status)) return signal("FAILED", "  ·  open to retry");
        if (Labels.inProgress(status)) {
            String detail = note.optString("status_message", "");
            return signal("PROCESSING", detail.isEmpty() || "null".equals(detail) ? "…" : "  ·  " + detail);
        }
        StringBuilder line = new StringBuilder();
        boolean fresh = "new".equals(note.optString("user_state"));
        if (fresh) line.append("● NEW  ");
        String intent = Labels.intent(note.optString("intent", null));
        if (!intent.isEmpty()) line.append(intent.toUpperCase(Locale.ROOT));
        int open = Labels.openActions(note);
        if (open > 0) line.append(line.length() > 0 ? "  ·  " : "").append(open).append(" TO DO");
        String state = note.optString("user_state");
        if ("done".equals(state) || "archived".equals(state)) {
            line.append(line.length() > 0 ? "  ·  " : "").append(Labels.state(state).toUpperCase(Locale.ROOT));
        }
        if (line.length() == 0) return "SAVED";
        return fresh ? signal("● NEW", line.substring("● NEW".length())) : line.toString();
    }

    static CharSequence signal(String loud, String quiet) {
        android.text.SpannableString text = new android.text.SpannableString(loud + quiet);
        text.setSpan(new android.text.style.ForegroundColorSpan(Sheet.SIGNAL), 0, loud.length(), 0);
        return text;
    }

}
