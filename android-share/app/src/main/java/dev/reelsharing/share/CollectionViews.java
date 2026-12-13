package dev.reelsharing.share;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Collections on the phone (docs/collections.md): the chip strip on the vault, the
 * chips on a save, the picker, and the command box. Everything but the command box
 * works offline; changes go through the vault's outbox.
 *
 * A background sync can change the vault under an open screen or sheet at any time
 * (a collection renamed, merged or deleted elsewhere), so every tap checks the vault
 * again instead of trusting what was on screen when the sheet opened.
 */
final class CollectionViews {
    private static final int MAX_NAME = 40;      // the server's limit (collections.name)
    private static final int MAX_COMMAND = 300;  // POST /collections/command

    private CollectionViews() {}

    /** "✦ Organize" plus one chip per collection that has saves, scrolling sideways. */
    static View strip(Activity activity, JSONArray collections, Runnable afterCommand) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        TextView organize = chip(activity, "", true, v -> command(activity, afterCommand));
        row.addView(organize);
        int shown = 0;
        for (int i = 0; collections != null && i < collections.length(); i++) {
            JSONObject c = collections.optJSONObject(i);
            int count = c == null ? 0 : c.optInt("count");
            String id = c == null ? "" : c.optString("id");
            if (count <= 0 || id.isEmpty()) continue;   // empty ones wait in the picker
            String name = field(c, "name");
            // The name is cut here, not by the chip, so the count always shows.
            row.addView(chip(activity, shorten(label(c), 26) + "  " + count, false,
                    v -> CollectionActivity.open(activity, id, name)));
            shown++;
        }
        organize.setText("✦  " + (shown == 0 ? "Organize my vault" : "Organize"));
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
            if (c == null) continue;   // deleted or merged elsewhere; the save's next sync drops the link
            String name = field(c, "name");
            TextView chip = chip(activity, label(c), false, v -> CollectionActivity.open(activity, id, name));
            chip.setOnLongClickListener(v -> {
                Dialogs.show(activity, new Sheet(activity).sticker("Collection", Sheet.SIGNAL)
                        .title("Take it out of “" + displayName(c) + "”?")
                        .message("The save stays in your vault.")
                        .primary("Take it out", () -> {
                            if (Vault.collectionIds(vault.note(noteId)).contains(id)) {
                                vault.removeFromCollection(noteId, id);
                            }
                            changed.run();
                        })
                        .secondary("Keep it", () -> { })
                        .create());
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
        if (note == null) {   // deleted by a sync a moment ago: let the screen close
            changed.run();
            return;
        }
        List<String> current = Vault.collectionIds(note);
        LinearLayout list = Sheet.column(activity, 8);
        Dialog[] shown = new Dialog[1];
        boolean[] done = {false};   // one choice per sheet, even with a quick double tap
        JSONArray all = vault.collections();
        for (int i = 0; i < all.length(); i++) {
            JSONObject c = all.optJSONObject(i);
            String id = c == null ? "" : c.optString("id");
            if (id.isEmpty()) continue;
            String known = field(c, "name");
            boolean in = current.contains(id);
            TextView option = Sheet.text(activity, (in ? "✓  " : "") + label(c), 15, in ? Sheet.SIGNAL : Sheet.TEXT, Sheet.BOLD);
            option.setPadding(Sheet.px(activity, 14), Sheet.px(activity, 12), Sheet.px(activity, 14), Sheet.px(activity, 12));
            option.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(activity, 10), 0, 0));
            option.setOnClickListener(v -> {
                if (done[0]) return;
                done[0] = true;
                Dialogs.dismiss(shown[0]);
                toggle(activity, noteId, id, known, in);
                changed.run();
            });
            list.addView(option);
        }
        EditText name = input(activity, "New collection, e.g. Goa trip");
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(MAX_NAME)});
        Runnable make = () -> {
            if (done[0]) return;
            String typed = Vault.cleanName(name.getText().toString());
            if (typed.isEmpty()) {
                toast(activity, "Type a name for the collection.");
                return;
            }
            done[0] = true;
            Dialogs.dismiss(shown[0]);
            fileUnder(activity, noteId, typed);
            changed.run();
        };
        name.setOnEditorActionListener((v, actionId, event) -> {
            make.run();
            return true;
        });
        // A button too, shown once there's a name: not everyone finds the keyboard's Enter.
        TextView add = Sheet.button(activity, "", true, v -> make.run());
        add.setVisibility(View.GONE);
        name.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                String typed = Vault.cleanName(s.toString());
                add.setVisibility(typed.isEmpty() ? View.GONE : View.VISIBLE);
                add.setText("Add to “" + shorten(typed, 24) + "”");
            }
        });
        LinearLayout content = Sheet.column(activity, 12);
        if (list.getChildCount() > 0) {
            ScrollView scroll = new ScrollView(activity);
            scroll.addView(list);
            content.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    Math.min(Sheet.px(activity, 300), Sheet.px(activity, 54) * list.getChildCount())));
        }
        content.addView(name);
        content.addView(add);
        Sheet sheet = new Sheet(activity).sticker("Collections", Sheet.SIGNAL)
                .title("Add to a collection")
                .view(content)
                .link("Close", () -> { });
        shown[0] = sheet.create();
        withKeyboard(shown[0]);
        Dialogs.show(activity, shown[0]);
    }

    /** Several picked saves into one collection: an existing one, or a new name. */
    static void pickMany(Activity activity, java.util.Collection<String> noteIds, Runnable changed) {
        Vault vault = Vault.get(activity);
        LinearLayout list = Sheet.column(activity, 8);
        Dialog[] shown = new Dialog[1];
        boolean[] done = {false};
        JSONArray all = vault.collections();
        for (int i = 0; i < all.length(); i++) {
            JSONObject c = all.optJSONObject(i);
            String id = c == null ? "" : c.optString("id");
            if (id.isEmpty()) continue;
            String known = field(c, "name");
            TextView option = Sheet.text(activity, label(c), 15, Sheet.TEXT, Sheet.BOLD);
            option.setPadding(Sheet.px(activity, 14), Sheet.px(activity, 12), Sheet.px(activity, 14), Sheet.px(activity, 12));
            option.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(activity, 10), 0, 0));
            option.setOnClickListener(v -> {
                if (done[0]) return;
                done[0] = true;
                Dialogs.dismiss(shown[0]);
                for (String noteId : noteIds) {
                    JSONObject note = vault.note(noteId);
                    if (note != null && !Vault.collectionIds(note).contains(id)) vault.addToCollection(noteId, id, known);
                }
                toast(activity, "Added to “" + shorten(label(c), 24) + "”");
                changed.run();
            });
            list.addView(option);
        }
        EditText name = input(activity, "New collection, e.g. Goa trip");
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(MAX_NAME)});
        Runnable make = () -> {
            if (done[0]) return;
            String typed = Vault.cleanName(name.getText().toString());
            if (typed.isEmpty()) {
                toast(activity, "Type a name for the collection.");
                return;
            }
            done[0] = true;
            Dialogs.dismiss(shown[0]);
            for (String noteId : noteIds) fileUnder(activity, noteId, typed);
            changed.run();
        };
        name.setOnEditorActionListener((v, actionId, event) -> {
            make.run();
            return true;
        });
        TextView add = Sheet.button(activity, "Add", true, v -> make.run());
        LinearLayout content = Sheet.column(activity, 12);
        if (list.getChildCount() > 0) {
            ScrollView scroll = new ScrollView(activity);
            scroll.addView(list);
            content.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    Math.min(Sheet.px(activity, 300), Sheet.px(activity, 54) * list.getChildCount())));
        }
        content.addView(name);
        content.addView(add);
        shown[0] = new Sheet(activity).sticker("Collections", Sheet.SIGNAL)
                .title(noteIds.size() == 1 ? "Add 1 save to a collection" : "Add " + noteIds.size() + " saves to a collection")
                .view(content).link("Close", () -> { }).create();
        withKeyboard(shown[0]);
        Dialogs.show(activity, shown[0]);
    }

    /** Add or take out, checked again now: a sync may have changed things since the picker opened. */
    private static void toggle(Activity activity, String noteId, String id, String name, boolean wasIn) {
        Vault vault = Vault.get(activity);
        JSONObject note = vault.note(noteId);
        if (note == null) return;   // the save went meanwhile; changed.run() closes its screen
        boolean in = Vault.collectionIds(note).contains(id);
        if (wasIn) {
            if (in) vault.removeFromCollection(noteId, id);
        } else if (!in) {
            if (vault.collection(id) != null) vault.addToCollection(noteId, id, name);
            else if (!name.isEmpty()) fileUnder(activity, noteId, name);   // merged or deleted meanwhile: go by its name
        }
    }

    /** File a save under a name: the existing collection ("recipes" is "Recipe") or a new one. */
    private static void fileUnder(Activity activity, String noteId, String name) {
        Vault vault = Vault.get(activity);
        JSONObject note = vault.note(noteId);
        if (note == null || Vault.cleanName(name).isEmpty()) return;
        String id = vault.createCollection(name);
        if (id == null) {   // a name that cleans to nothing, or 80 collections already
            toast(activity, "You have the most collections there can be (80). Delete one first.");
            return;
        }
        if (Vault.collectionIds(note).contains(id)) {
            JSONObject c = vault.collection(id);
            toast(activity, "Already in “" + (c == null ? Vault.cleanName(name) : displayName(c)) + "”.");
            return;
        }
        vault.addToCollection(noteId, id, name);
    }

    /** "Make a collection for my Goa trip": the AI proposes, the server checks and applies. */
    static void command(Activity activity, Runnable after) {
        EditText text = input(activity, "e.g. group my food reels · make a Goa trip collection");
        text.setSingleLine(false);
        text.setMaxLines(4);
        text.setImeOptions(EditorInfo.IME_ACTION_DONE);
        text.setRawInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        text.setFilters(new InputFilter[]{new InputFilter.LengthFilter(MAX_COMMAND)});
        Sheet sheet = new Sheet(activity).sticker("Organize", Sheet.SIGNAL)
                .title("Tell your vault how to organize")
                .message("Make, rename or delete collections and move saves between them, in your own words.")
                .view(text);
        Dialog[] shown = new Dialog[1];
        boolean[] sent = {false};   // "Do it" twice, or Enter then "Do it", sends once
        Runnable run = () -> {
            if (sent[0]) return;
            String said = text.getText().toString().trim().replaceAll("\\s+", " ");
            if (said.isEmpty()) {
                toast(activity, "Say what to change first.");
                return;
            }
            sent[0] = true;
            Dialogs.dismiss(shown[0]);
            runCommand(activity, said.length() > MAX_COMMAND ? said.substring(0, MAX_COMMAND) : said, after);
        };
        text.setOnEditorActionListener((v, actionId, event) -> {
            run.run();
            return true;
        });
        sheet.primary("Do it", run).link("Organize everything for me", () -> {
            if (sent[0]) return;
            sent[0] = true;
            organize(activity, after);
        });
        shown[0] = sheet.create();
        // primary() dismisses before running; keep the sheet when the box is empty.
        TextView go = sheet.button(Sheet.PRIMARY);
        go.setOnClickListener(v -> run.run());
        withKeyboard(shown[0]);
        Dialogs.show(activity, shown[0]);
    }

    private static void runCommand(Activity activity, String said, Runnable after) {
        Context app = activity.getApplicationContext();
        Dialog working = Dialogs.show(activity, new Sheet(activity).sticker("Organize", Sheet.SIGNAL)
                .view(Sheet.spinner(activity, "Organizing…")).cancelable(false).create());
        ReelClient.IO.execute(() -> {
            String title;
            String body;
            String keyButton = null;
            try {
                ReelClient client = new ReelClient(app);
                JSONObject answer = client.collectionCommand(said);
                JSONArray latest = answer.optJSONArray("collections");
                if (latest != null) Vault.get(app).adoptCollections(latest);   // shown even if the sync below fails
                try {
                    Vault.get(app).sync(client, false);   // the strip and screens read the vault
                } catch (Exception ignored) {
                    // The change is on the server; the next sync brings it.
                }
                JSONArray changes = answer.optJSONArray("changes");
                title = changes != null && changes.length() > 0 ? "Done" : "Nothing changed";
                body = outcome(answer);
            } catch (ReelClient.ApiError e) {
                String code = code(e.detail);
                if (e.status == 402) {
                    title = "ai_key_rejected".equals(code) ? "Your AI key was rejected"
                            : "ai_key_limited".equals(code) ? "Your AI key hit its limit"
                            : "This needs your AI key";
                    body = message(e.detail, "Organizing uses your own AI key. Add a free Groq key, then try again.");
                    keyButton = "ai_key_rejected".equals(code) || "ai_key_limited".equals(code)
                            ? "Open AI keys" : "Add your AI key";
                } else if (e.status == 429) {
                    title = "Too many at once";
                    body = "Wait a minute, then try again.";
                } else if (e.status >= 500) {
                    title = "Couldn't do that right now";
                    body = message(e.detail, "The server had a problem. Try again in a minute.");
                } else {
                    title = "Couldn't do that";
                    body = message(e.detail, "Try saying it another way.");
                }
            } catch (ReelClient.SignInRequired e) {
                title = "Sign in again";
                body = "You were signed out. Sign in from the vault, then try again.";
            } catch (java.io.IOException e) {
                title = "You're offline";
                body = "Organizing needs a connection. Adding a save to a collection works offline: open the save and tap + Collection.";
            } catch (Exception e) {
                title = "Couldn't do that";
                body = "The answer didn't make sense. Try again in a minute.";
            }
            final String t = title;
            final String b = body;
            final String key = keyButton;
            activity.runOnUiThread(() -> {
                Dialogs.dismiss(working);
                if (activity.isFinishing() || activity.isDestroyed()) return;
                Sheet result = new Sheet(activity).sticker("Organize", Sheet.SIGNAL).title(t);
                if (!b.isEmpty()) longMessage(activity, result, b);
                if (key != null) result.primary(key, () -> KeysActivity.open(activity)).link("Close", () -> { });
                else result.primary("OK", () -> { });
                Dialogs.show(activity, result.create());
                after.run();
            });
        });
    }

    /** Ask the server to file every save that has no collection yet (in the background). */
    private static void organize(Activity activity, Runnable after) {
        Context app = activity.getApplicationContext();
        ReelClient.IO.execute(() -> {
            String message;
            try {
                JSONObject answer = new ReelClient(app).organizeCollections();
                int queued = answer.optInt("queued");
                message = queued == 0 ? "Everything already has a collection."
                        : "Filing " + queued + (queued == 1 ? " save" : " saves") + " into collections. They'll appear in a minute.";
                SyncJob.follow(app);
            } catch (ReelClient.ApiError e) {
                message = e.status == 402 ? "Organizing needs your own AI key (⋯ → AI keys)." : "Couldn't start that. Try again.";
            } catch (ReelClient.SignInRequired e) {
                message = "You were signed out. Sign in, then try again.";
            } catch (Exception e) {
                message = "Organizing needs a connection.";
            }
            final String m = message;
            activity.runOnUiThread(() -> {
                Toast.makeText(app, m, Toast.LENGTH_LONG).show();
                if (!activity.isFinishing() && !activity.isDestroyed()) after.run();
            });
        });
    }

    /** The reply, what changed, and what was skipped, each said once. */
    private static String outcome(JSONObject answer) {
        List<String> skipped = new ArrayList<>();
        JSONArray raw = answer.optJSONArray("skipped");
        for (int i = 0; raw != null && i < raw.length(); i++) {
            String item = raw.isNull(i) ? "" : raw.optString(i, "").trim();
            if (!item.isEmpty() && !"null".equals(item)) skipped.add(item);
        }
        String reply = field(answer, "reply");
        // The server also appends the skipped list to its reply; it's shown below as a list.
        int cut = skipped.isEmpty() ? -1 : reply.lastIndexOf(" Skipped: ");
        if (cut >= 0) reply = reply.substring(0, cut).trim();
        StringBuilder out = new StringBuilder(reply);
        String changes = describe(answer.optJSONArray("changes"));
        if (!changes.isEmpty()) out.append(out.length() == 0 ? "" : "\n\n").append(changes);
        if (!skipped.isEmpty()) {
            out.append(out.length() == 0 ? "" : "\n\n").append("Skipped:");
            for (int i = 0; i < skipped.size() && i < 6; i++) out.append("\n•  ").append(skipped.get(i));
            if (skipped.size() > 6) out.append("\n•  and ").append(skipped.size() - 6).append(" more");
        }
        return out.toString();
    }

    private static String describe(JSONArray changes) {
        if (changes == null || changes.length() == 0) return "";
        StringBuilder out = new StringBuilder();
        int shown = 0;
        for (int i = 0; i < changes.length() && shown < 8; i++) {
            JSONObject c = changes.optJSONObject(i);
            if (c == null) continue;
            String op = c.optString("op");
            JSONObject target = c.optJSONObject("collection");
            String name = target != null ? field(target, "name") : field(c, "collection");
            if (name.isEmpty()) name = field(c, "name");
            int n = Math.max(0, c.optInt("count"));
            String line;
            switch (op) {
                case "create": line = "Made “" + name + "”"; break;
                case "rename": line = "Renamed “" + name + "” to “" + field(c, "to") + "”"; break;
                case "delete": line = "Deleted “" + name + "”"; break;
                case "add": line = "Added " + n + (n == 1 ? " save" : " saves") + " to “" + name + "”"; break;
                case "remove": line = "Took " + n + (n == 1 ? " save" : " saves") + " out of “" + name + "”"; break;
                default: continue;   // a kind this version doesn't know: the vault shows the result anyway
            }
            out.append(out.length() == 0 ? "" : "\n").append("•  ").append(line);
            shown++;
        }
        int more = changes.length() - shown;
        if (shown == 8 && more > 0) out.append("\n•  and ").append(more).append(" more");
        return out.toString();
    }

    /** A sheet message that scrolls when it's long, so the buttons under it stay on screen. */
    private static void longMessage(Activity activity, Sheet sheet, String text) {
        int lines = text.split("\n", -1).length;
        if (text.length() < 360 && lines <= 8) {
            sheet.message(text);
            return;
        }
        TextView words = Sheet.text(activity, text, 15, Sheet.MUTED, Sheet.BODY);
        words.setLineSpacing(Sheet.px(activity, 2), 1f);
        ScrollView box = new ScrollView(activity);
        box.addView(words);
        sheet.view(box);
        box.getLayoutParams().height = Math.round(activity.getResources().getDisplayMetrics().heightPixels * 0.4f);
    }

    /** The server's detail for people: a sentence or {"message"}; pydantic's list of problems isn't. */
    private static String message(String detail, String fallback) {
        String said = detail == null ? "" : detail.trim();
        if (said.isEmpty() || said.startsWith("[")) return fallback;
        if (!said.startsWith("{")) return said;
        try {
            String message = field(new JSONObject(said), "message");
            return message.isEmpty() ? fallback : message;
        } catch (Exception e) {
            return fallback;
        }
    }

    /** {"code": "needs_ai_key", …} → "needs_ai_key"; "" otherwise. */
    private static String code(String detail) {
        String said = detail == null ? "" : detail.trim();
        if (!said.startsWith("{")) return "";
        try {
            return field(new JSONObject(said), "code");
        } catch (Exception e) {
            return "";
        }
    }

    /** A text field: "" when missing, JSON null, the string "null" or blank. */
    static String field(JSONObject object, String key) {
        if (object == null || object.isNull(key)) return "";
        String value = object.optString(key, "").trim();
        return "null".equals(value) ? "" : value;
    }

    /** The collection's name, never blank on screen. */
    static String displayName(JSONObject c) {
        String name = field(c, "name");
        return name.isEmpty() ? "Untitled collection" : name;
    }

    static String label(JSONObject c) {
        String emoji = field(c, "emoji");
        return (emoji.isEmpty() ? "" : emoji + "  ") + displayName(c);
    }

    /** Cut to {@code max} characters with "…", never through the middle of an emoji. */
    static String shorten(String value, int max) {
        if (value.length() <= max) return value;
        int end = max - 1;
        if (Character.isHighSurrogate(value.charAt(end - 1))) end--;
        return value.substring(0, end).trim() + "…";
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
        Motion.press(chip);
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

    static void withKeyboard(Dialog dialog) {
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
    }

    private static void toast(Activity activity, String text) {
        Toast.makeText(activity.getApplicationContext(), text, Toast.LENGTH_SHORT).show();
    }
}
