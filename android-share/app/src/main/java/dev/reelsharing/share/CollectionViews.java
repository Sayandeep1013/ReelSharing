package dev.reelsharing.share;

import android.app.Activity;
import android.app.Dialog;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;

/**
 * Collections on the phone (docs/collections.md): the chip strip on the vault, the
 * chips on a save, the picker, and the command box. Everything but the command box
 * works offline; changes go through the vault's outbox.
 */
final class CollectionViews {
    private CollectionViews() {}

    /** "✦ Organize" plus one chip per collection, scrolling sideways. Null when signed out of everything. */
    static View strip(Activity activity, JSONArray collections, Runnable afterCommand) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(chip(activity, "✦  " + (collections.length() == 0 ? "Organize my vault" : "Organize"), true,
                v -> command(activity, afterCommand)));
        for (int i = 0; i < collections.length(); i++) {
            JSONObject c = collections.optJSONObject(i);
            if (c == null || c.optInt("count") == 0) continue;
            String id = c.optString("id");
            row.addView(chip(activity, label(c) + "  " + c.optInt("count"), false,
                    v -> CollectionActivity.open(activity, id)));
        }
        HorizontalScrollView scroll = new HorizontalScrollView(activity);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        scroll.addView(row);
        return scroll;
    }

    /** A save's collections (tap opens one, long-press removes it) and "+ Collection". */
    static View onNote(Activity activity, String noteId, JSONObject note, Runnable changed) {
        Vault vault = Vault.get(activity);
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (String id : Vault.collectionIds(note)) {
            JSONObject c = vault.collection(id);
            if (c == null) continue;
            TextView chip = chip(activity, label(c), false, v -> CollectionActivity.open(activity, id));
            chip.setOnLongClickListener(v -> {
                new Sheet(activity).sticker("Collection", Sheet.SIGNAL)
                        .title("Take it out of “" + c.optString("name") + "”?")
                        .message("The save stays in your vault.")
                        .primary("Take it out", () -> {
                            vault.removeFromCollection(noteId, id);
                            changed.run();
                        })
                        .secondary("Keep it", () -> { })
                        .create().show();
                return true;
            });
            row.addView(chip);
        }
        row.addView(chip(activity, "+  Collection", true, v -> pick(activity, noteId, changed)));
        HorizontalScrollView scroll = new HorizontalScrollView(activity);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(row);
        return scroll;
    }

    /** Put a save in a collection: tap an existing one, or type a new name. */
    static void pick(Activity activity, String noteId, Runnable changed) {
        Vault vault = Vault.get(activity);
        JSONObject note = vault.note(noteId);
        List<String> current = Vault.collectionIds(note);
        LinearLayout list = Sheet.column(activity, 8);
        Dialog[] shown = new Dialog[1];
        JSONArray all = vault.collections();
        for (int i = 0; i < all.length(); i++) {
            JSONObject c = all.optJSONObject(i);
            if (c == null) continue;
            String id = c.optString("id");
            boolean in = current.contains(id);
            TextView option = Sheet.text(activity, (in ? "✓  " : "") + label(c), 15, in ? Sheet.SIGNAL : Sheet.TEXT, Sheet.BOLD);
            option.setPadding(Sheet.px(activity, 14), Sheet.px(activity, 12), Sheet.px(activity, 14), Sheet.px(activity, 12));
            option.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(activity, 10), 0, 0));
            option.setOnClickListener(v -> {
                if (in) vault.removeFromCollection(noteId, id);
                else vault.addToCollection(noteId, id);
                if (shown[0] != null) shown[0].dismiss();
                changed.run();
            });
            list.addView(option);
        }
        EditText name = input(activity, "New collection, e.g. Goa trip");
        name.setOnEditorActionListener((v, actionId, event) -> {
            String typed = name.getText().toString().trim();
            if (typed.isEmpty()) return false;
            vault.addToCollection(noteId, vault.createCollection(typed));
            if (shown[0] != null) shown[0].dismiss();
            changed.run();
            return true;
        });
        LinearLayout content = Sheet.column(activity, 12);
        if (list.getChildCount() > 0) {
            android.widget.ScrollView scroll = new android.widget.ScrollView(activity);
            scroll.addView(list);
            content.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    Math.min(Sheet.px(activity, 300), Sheet.px(activity, 54) * list.getChildCount())));
        }
        content.addView(name);
        Sheet sheet = new Sheet(activity).sticker("Collections", Sheet.SIGNAL)
                .title("Add to a collection")
                .view(content)
                .link("Close", () -> { });
        shown[0] = sheet.create();
        withKeyboard(shown[0]);
        shown[0].show();
    }

    /** "Make a collection for my Goa trip": the AI proposes, the server checks and applies. */
    static void command(Activity activity, Runnable after) {
        EditText text = input(activity, "e.g. group my food reels · make a Goa trip collection");
        text.setSingleLine(false);
        text.setMaxLines(4);
        text.setImeOptions(EditorInfo.IME_ACTION_DONE);
        text.setRawInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        Sheet sheet = new Sheet(activity).sticker("Organize", Sheet.SIGNAL)
                .title("Tell your vault how to organize")
                .message("Make, rename or delete collections and move saves between them, in your own words.")
                .view(text);
        Dialog[] shown = new Dialog[1];
        Runnable run = () -> {
            String said = text.getText().toString().trim();
            if (said.isEmpty()) return;
            if (shown[0] != null) shown[0].dismiss();
            runCommand(activity, said.length() > 300 ? said.substring(0, 300) : said, after);
        };
        text.setOnEditorActionListener((v, actionId, event) -> {
            run.run();
            return true;
        });
        sheet.primary("Do it", run).link("Organize everything for me", () -> organize(activity, after));
        shown[0] = sheet.create();
        // primary() dismisses before running; keep the sheet when the box is empty.
        TextView go = sheet.button(Sheet.PRIMARY);
        go.setOnClickListener(v -> run.run());
        withKeyboard(shown[0]);
        shown[0].show();
    }

    private static void runCommand(Activity activity, String said, Runnable after) {
        Dialog working = new Sheet(activity).sticker("Organize", Sheet.SIGNAL)
                .view(Sheet.spinner(activity, "Organizing…")).cancelable(false).create();
        working.show();
        ReelClient.IO.execute(() -> {
            String title;
            String body;
            boolean needsKey = false;
            try {
                ReelClient client = new ReelClient(activity);
                JSONObject answer = client.collectionCommand(said);
                try {
                    Vault.get(activity).sync(client, false);
                } catch (Exception ignored) {
                    // The change is on the server; the next sync brings it.
                }
                title = answer.optString("reply", "Done.");
                body = describe(answer.optJSONArray("changes"));
            } catch (ReelClient.ApiError e) {
                needsKey = e.status == 402;
                title = needsKey ? "This needs your AI key" : "Couldn't do that";
                body = needsKey ? "Organizing uses your own AI key. Add a free Groq key, then try again."
                        : readable(e.detail);
            } catch (Exception e) {
                title = "You're offline";
                body = "Organizing needs a connection. Adding a save to a collection works offline: open the save and tap + Collection.";
            }
            final String t = title;
            final String b = body;
            final boolean key = needsKey;
            activity.runOnUiThread(() -> {
                working.dismiss();
                if (activity.isFinishing() || activity.isDestroyed()) return;
                Sheet result = new Sheet(activity).sticker("Organize", Sheet.SIGNAL).title(t);
                if (!b.isEmpty()) result.message(b);
                if (key) result.primary("Add your AI key", () -> KeysActivity.open(activity)).link("Close", () -> { });
                else result.primary("OK", () -> { });
                result.create().show();
                after.run();
            });
        });
    }

    /** Ask the server to file every save that has no collection yet (in the background). */
    private static void organize(Activity activity, Runnable after) {
        ReelClient.IO.execute(() -> {
            String message;
            try {
                JSONObject answer = new ReelClient(activity).organizeCollections();
                int queued = answer.optInt("queued");
                message = queued == 0 ? "Everything already has a collection."
                        : "Filing " + queued + (queued == 1 ? " save" : " saves") + " into collections. They'll appear in a minute.";
                SyncJob.follow(activity.getApplicationContext());
            } catch (ReelClient.ApiError e) {
                message = e.status == 402 ? "Organizing needs your own AI key (⋯ → AI keys)." : "Couldn't start that. Try again.";
            } catch (Exception e) {
                message = "Organizing needs a connection.";
            }
            final String m = message;
            activity.runOnUiThread(() -> {
                Toast.makeText(activity, m, Toast.LENGTH_LONG).show();
                after.run();
            });
        });
    }

    private static String describe(JSONArray changes) {
        if (changes == null || changes.length() == 0) return "";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < changes.length() && i < 8; i++) {
            JSONObject c = changes.optJSONObject(i);
            if (c == null) continue;
            String op = c.optString("op");
            String name = c.optString("collection", c.optString("name"));
            int n = c.optInt("count");
            String line;
            switch (op) {
                case "create": line = "Made “" + name + "”"; break;
                case "rename": line = "Renamed “" + name + "” to “" + c.optString("to") + "”"; break;
                case "delete": line = "Deleted “" + name + "”"; break;
                case "add": line = "Added " + n + (n == 1 ? " save" : " saves") + " to “" + name + "”"; break;
                case "remove": line = "Took " + n + (n == 1 ? " save" : " saves") + " out of “" + name + "”"; break;
                default: line = op + " " + name;
            }
            out.append(out.length() == 0 ? "" : "\n").append("•  ").append(line);
        }
        return out.toString();
    }

    /** The server's detail: a sentence, or {"message": …}. */
    private static String readable(String detail) {
        if (detail == null || detail.isEmpty()) return "Try saying it another way.";
        if (!detail.startsWith("{")) return detail;
        try {
            String message = new JSONObject(detail).optString("message", "");
            return message.isEmpty() ? "Try saying it another way." : message;
        } catch (Exception e) {
            return "Try saying it another way.";
        }
    }

    static String label(JSONObject c) {
        String emoji = c.isNull("emoji") ? "" : c.optString("emoji", "");
        return (emoji.isEmpty() ? "" : emoji + "  ") + c.optString("name");
    }

    static TextView chip(Activity activity, String value, boolean signal, View.OnClickListener click) {
        TextView chip = Sheet.text(activity, value, 13, signal ? Sheet.SIGNAL : Sheet.TEXT, Sheet.BOLD);
        chip.setSingleLine(true);
        chip.setEllipsize(TextUtils.TruncateAt.END);
        chip.setMaxWidth(Sheet.px(activity, 240));
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setPadding(Sheet.px(activity, 14), Sheet.px(activity, 9), Sheet.px(activity, 14), Sheet.px(activity, 9));
        chip.setBackground(Sheet.shape(signal ? 0 : Sheet.SURFACE, Sheet.px(activity, 20), Sheet.px(activity, 1),
                signal ? Sheet.SIGNAL : Sheet.LINE));
        chip.setOnClickListener(click);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.rightMargin = Sheet.px(activity, 8);
        chip.setLayoutParams(params);
        return chip;
    }

    static EditText input(Activity activity, String hint) {
        EditText box = new EditText(activity);
        box.setHint(hint);
        box.setHintTextColor(Sheet.MUTED);
        box.setTextColor(Sheet.TEXT);
        box.setTextSize(15);
        box.setSingleLine(true);
        box.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        box.setImeOptions(EditorInfo.IME_ACTION_DONE);
        box.setPadding(Sheet.px(activity, 14), Sheet.px(activity, 12), Sheet.px(activity, 14), Sheet.px(activity, 12));
        box.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(activity, 12), Sheet.px(activity, 1), Sheet.LINE));
        return box;
    }

    private static void withKeyboard(Dialog dialog) {
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
    }

}
