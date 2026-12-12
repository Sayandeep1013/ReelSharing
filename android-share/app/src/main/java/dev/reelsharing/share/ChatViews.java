package dev.reelsharing.share;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.TypefaceSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Date;
import java.util.Locale;

/** How a chat looks: questions, answers with numbered saves, and what was done, with Undo. */
final class ChatViews {
    private static final int SHOWN_SAVES = 5;

    private ChatViews() {}

    /** What the message views ask of the screen they're on. */
    interface Host {
        void redraw();
        void retry(ChatStore.Message question);
        void askAgain(ChatStore.Message answer);
    }

    /** On the home screen: looks like a message box, opens the chat. */
    static View askBar(Activity activity) {
        TextView bar = Sheet.text(activity, "Ask your saves anything…", 15, Sheet.MUTED, Sheet.BODY);
        int pad = Sheet.px(activity, 16);
        bar.setPadding(pad, Sheet.px(activity, 15), pad, Sheet.px(activity, 15));
        bar.setBackground(Sheet.shape(Sheet.SURFACE, Sheet.px(activity, 14), Sheet.px(activity, 1), Sheet.SIGNAL));
        bar.setContentDescription("Ask your saves");
        bar.setSingleLine(true);
        bar.setOnClickListener(v -> activity.startActivity(new Intent(activity, ChatActivity.class)));
        return bar;
    }

    // ── A question ─────────────────────────────────────────────────────────

    static View question(Activity activity, ChatStore.Message m) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.END);
        String about = m.data.optString("note_id");
        if (!about.isEmpty()) {
            JSONObject note = Vault.get(activity).note(about);
            TextView tag = mono(activity, "ABOUT  " + (note == null ? "A SAVE" : CollectionViews.shorten(Labels.title(note), 40)), Sheet.MUTED);
            tag.setPadding(0, 0, 0, Sheet.px(activity, 6));
            box.addView(tag, wrap());
        }
        TextView text = Sheet.text(activity, m.text, 16, Sheet.TEXT, Sheet.BODY);
        text.setPadding(Sheet.px(activity, 14), Sheet.px(activity, 11), Sheet.px(activity, 14), Sheet.px(activity, 11));
        text.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(activity, 16), 0, 0));
        text.setMaxWidth(Math.round(activity.getResources().getDisplayMetrics().widthPixels * 0.8f));
        text.setOnLongClickListener(v -> copy(activity, m.text));
        box.addView(text, wrap());
        return box;
    }

    /** Why a question has no answer, what can be done about it, and what the phone finds by itself. */
    static View failure(Activity activity, ChatStore.Message m, Host host) {
        JSONObject why = m.data.optJSONObject("why");
        String code = why == null ? "" : why.optString("code");
        LinearLayout box = Sheet.column(activity, 0);
        String message = why == null ? "This question wasn't answered." : why.optString("message");
        box.addView(Sheet.text(activity, message, 16, Sheet.TEXT, Sheet.BOLD));
        long retryAt = why == null ? -1 : Times.parse(why.optString("retry_at"));
        if (retryAt > System.currentTimeMillis()) {
            box.addView(Sheet.text(activity, "The first one is back at " + time(activity, retryAt)
                    + ". Adding another free key helps.", 14, Sheet.MUTED, Sheet.BODY), Sheet.wide(activity, 4));
        }
        LinearLayout buttons = new LinearLayout(activity);
        buttons.addView(CollectionViews.chip(activity, "Try again", true, v -> host.retry(m)));
        if ("no_key".equals(code) || "resting".equals(code)) {
            buttons.addView(CollectionViews.chip(activity, "AI keys", false, v -> KeysActivity.open(activity)));
        }
        box.addView(buttons, Sheet.wide(activity, 12));

        JSONArray found = Vault.get(activity).searchAny(m.text, 5);
        if (found.length() > 0) {
            box.addView(mono(activity, "FOUND ON YOUR PHONE, WITHOUT AI", Sheet.MUTED), Sheet.wide(activity, 20));
            for (int i = 0; i < found.length(); i++) {
                JSONObject note = found.optJSONObject(i);
                if (note != null) box.addView(save(activity, 0, note.optString("id"), Labels.title(note)), Sheet.wide(activity, 8));
            }
        }
        return box;
    }

    // ── An answer ──────────────────────────────────────────────────────────

    static TextView body(Activity activity) {
        TextView text = Sheet.text(activity, "", 16, Sheet.TEXT, Sheet.BODY);
        text.setLineSpacing(Sheet.px(activity, 4), 1f);
        return text;
    }

    static View answer(Activity activity, ChatStore.Message m, Host host) {
        LinearLayout box = Sheet.column(activity, 0);
        JSONArray saves = list(m.data, "saves");
        TextView text = body(activity);
        text.setText(styled(activity, m.text, saves));
        text.setMovementMethod(LinkMovementMethod.getInstance());
        text.setOnLongClickListener(v -> copy(activity, m.text));
        box.addView(text);

        if (m.data.optBoolean("cut_off")) {
            LinearLayout row = new LinearLayout(activity);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.addView(mono(activity, "CUT OFF   ", Sheet.MUTED));
            row.addView(CollectionViews.chip(activity, "Try again", true, v -> host.askAgain(m)));
            box.addView(row, Sheet.wide(activity, 12));
        }

        JSONArray actions = list(m.data, "actions");
        for (int i = 0; i < actions.length(); i++) {
            JSONObject action = actions.optJSONObject(i);
            if (action != null) box.addView(action(activity, m, action, host), Sheet.wide(activity, i == 0 ? 16 : 8));
        }

        if (saves.length() > 0) box.addView(saves(activity, saves), Sheet.wide(activity, 16));

        JSONArray others = list(m.data, "others");
        if (others.length() > 0) {
            box.addView(mono(activity, "NOT THE ONE? IT COULD ALSO BE", Sheet.MUTED), Sheet.wide(activity, 16));
            for (int i = 0; i < others.length(); i++) {
                JSONObject other = others.optJSONObject(i);
                if (other == null) continue;
                box.addView(save(activity, 0, other.optString("id"), other.optString("title")), Sheet.wide(activity, 8));
            }
        }

        JSONArray links = list(m.data, "links");
        for (int i = 0; i < links.length(); i++) {
            JSONObject link = links.optJSONObject(i);
            String url = link == null ? "" : link.optString("url");
            if (!url.startsWith("https://") && !url.startsWith("http://")) continue;
            TextView row = Sheet.text(activity, link.optString("title", url) + "  ↗", 14, Sheet.TEXT, Sheet.BOLD);
            row.setSingleLine(true);
            row.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            row.setPadding(0, Sheet.px(activity, 8), 0, Sheet.px(activity, 8));
            row.setOnClickListener(v -> Tabs.open(activity, url));
            box.addView(row, Sheet.wide(activity, i == 0 ? 12 : 0));
        }

        StringBuilder foot = new StringBuilder(m.data.optString("model").toUpperCase(Locale.ROOT));
        JSONObject coverage = m.data.optJSONObject("coverage");
        if (coverage != null) {
            foot.append(foot.length() > 0 ? "   ·   " : "").append("FROM ").append(coverage.optInt("read"))
                    .append(" OF ").append(coverage.optInt("total")).append(coverage.optInt("total") == 1 ? " SAVE" : " SAVES");
        }
        JSONObject instead = m.data.optJSONObject("instead");
        if (instead != null) {
            foot.append('\n').append((instead.optString("wanted") + " " + instead.optString("why")).toUpperCase(Locale.ROOT));
        }
        if (foot.length() > 0) box.addView(mono(activity, foot.toString(), Sheet.MUTED), Sheet.wide(activity, 14));
        return box;
    }

    private static CharSequence styled(Activity activity, String answer, JSONArray saves) {
        ChatText.Styled s = ChatText.style(answer);
        SpannableString out = new SpannableString(s.text);
        for (ChatText.Span span : s.spans) {
            if (span.kind == ChatText.BOLD) {
                out.setSpan(new TypefaceSpan("sans-serif-medium"), span.start, span.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (span.kind == ChatText.LABEL) {
                out.setSpan(new TypefaceSpan("monospace"), span.start, span.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                out.setSpan(new RelativeSizeSpan(0.75f), span.start, span.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                out.setSpan(new ForegroundColorSpan(Sheet.MUTED), span.start, span.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else {
                JSONObject save = saves.optJSONObject(span.value - 1);
                if (save == null) continue;
                String id = save.optString("id");
                out.setSpan(new ClickableSpan() {
                    @Override public void onClick(View widget) {
                        open(activity, id);
                    }

                    @Override public void updateDrawState(TextPaint paint) {
                        paint.setColor(Sheet.SIGNAL);
                        paint.setUnderlineText(false);
                    }
                }, span.start, span.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        return out;
    }

    /** The saves an answer came from, numbered as in its text. */
    private static View saves(Activity activity, JSONArray saves) {
        LinearLayout box = Sheet.column(activity, 8);
        boolean all = saves.length() <= SHOWN_SAVES + 1;
        for (int i = 0; i < saves.length(); i++) {
            JSONObject save = saves.optJSONObject(i);
            if (save == null) continue;
            View row = save(activity, i + 1, save.optString("id"), save.optString("title"));
            if (!all && i >= SHOWN_SAVES) row.setVisibility(View.GONE);
            box.addView(row);
        }
        if (!all) {
            TextView more = mono(activity, "+ " + (saves.length() - SHOWN_SAVES) + " MORE", Sheet.SIGNAL);
            more.setPadding(0, Sheet.px(activity, 8), 0, Sheet.px(activity, 8));
            more.setOnClickListener(v -> {
                for (int i = 0; i < box.getChildCount(); i++) box.getChildAt(i).setVisibility(View.VISIBLE);
                more.setVisibility(View.GONE);
            });
            box.addView(more);
        }
        return box;
    }

    /** One save as a slim row: its number in the text, its cover and its title. */
    private static View save(Activity activity, int number, String id, String title) {
        JSONObject note = Vault.get(activity).note(id);
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int pad = Sheet.px(activity, 8);
        row.setPadding(pad, pad, Sheet.px(activity, 12), pad);
        row.setBackground(Sheet.shape(Sheet.SURFACE, Sheet.px(activity, 12), 0, 0));
        if (number > 0) {
            TextView digit = Sheet.text(activity, String.valueOf(number), 12, Sheet.SIGNAL, Sheet.MONO);
            digit.setGravity(Gravity.CENTER);
            digit.setMinWidth(Sheet.px(activity, 24));
            row.addView(digit);
        }
        ImageView cover = new ImageView(activity);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(activity, 6), 0, 0));
        cover.setClipToOutline(true);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(Sheet.px(activity, 36), Sheet.px(activity, 48));
        size.leftMargin = Sheet.px(activity, number > 0 ? 4 : 0);
        row.addView(cover, size);
        if (note != null) Images.load(cover, Labels.cover(note), Sheet.px(activity, 80));

        LinearLayout words = new LinearLayout(activity);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(Sheet.px(activity, 12), 0, 0, 0);
        TextView name = Sheet.text(activity, note == null ? title : Labels.title(note), 14, Sheet.TEXT, Sheet.BOLD);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(name);
        words.addView(mono(activity, note == null ? "DELETED" : Labels.platform(note.optString("platform", null)), Sheet.MUTED));
        row.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (note == null) row.setAlpha(0.55f);
        row.setOnClickListener(v -> open(activity, id));
        return row;
    }

    private static void open(Activity activity, String id) {
        if (Vault.get(activity).note(id) == null) {
            Toast.makeText(activity, "That save was deleted.", Toast.LENGTH_SHORT).show();
            return;
        }
        NoteActivity.open(activity, id);
    }

    // ── What was done ──────────────────────────────────────────────────────

    private static View action(Activity activity, ChatStore.Message m, JSONObject action, Host host) {
        String id = action.optString("id");
        JSONObject outcome = m.applied.optJSONObject(id);
        String state = outcome == null ? "" : outcome.optString("s");
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Sheet.px(activity, 14), Sheet.px(activity, 10), Sheet.px(activity, 6), Sheet.px(activity, 10));
        row.setBackground(Sheet.shape(0, Sheet.px(activity, 12), Sheet.px(activity, 1), Sheet.LINE));

        LinearLayout words = new LinearLayout(activity);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(Sheet.text(activity, action.optString("label"), 14, Sheet.TEXT, Sheet.BOLD));
        String under = ChatActions.FAILED.equals(state) ? "Not done. " + outcome.optString("why") : action.optString("title");
        if (!under.isEmpty()) {
            TextView small = Sheet.text(activity, under, 12, Sheet.MUTED, Sheet.BODY);
            small.setMaxLines(2);
            small.setEllipsize(TextUtils.TruncateAt.END);
            words.addView(small);
        }
        row.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        String note = action.optString("note_id");
        if (ChatActions.DONE.equals(state)) {
            row.addView(button(activity, "UNDO", v -> undo(activity, m, action, outcome, host)));
        } else if (ChatActions.ASK.equals(state)) {
            if (Vault.get(activity).note(note) == null) {
                row.addView(tag(activity, "DELETED"));
            } else {
                row.addView(button(activity, "DELETE", v ->
                        NoteActivity.confirmDelete(activity, note, action.optString("title"), host::redraw)));
            }
        } else if (ChatActions.UNDONE.equals(state)) {
            row.addView(tag(activity, "UNDONE"));
            row.setAlpha(0.6f);
        }
        return row;
    }

    private static void undo(Activity activity, ChatStore.Message m, JSONObject action, JSONObject outcome, Host host) {
        ChatStore store = new ChatStore(activity);
        Vault vault = Vault.get(activity);
        // Marked first, so a second tap can't undo twice; taken back if it didn't work.
        store.setApplied(m.id, action.optString("id"), state(ChatActions.UNDONE));
        host.redraw();
        ReelClient.FETCH.execute(() -> {
            try {
                ChatActions.undo(vault, new ReelClient(activity), action, outcome);
            } catch (Exception e) {
                store.setApplied(m.id, action.optString("id"), outcome);
                activity.runOnUiThread(() -> {
                    if (activity.isDestroyed()) return;
                    Toast.makeText(activity, "Couldn't undo that. Check your connection.", Toast.LENGTH_SHORT).show();
                    host.redraw();
                });
            }
        });
    }

    private static JSONObject state(String value) {
        try {
            return new JSONObject().put("s", value);
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    // ── Small parts ────────────────────────────────────────────────────────

    static TextView mono(Activity activity, String value, int color) {
        TextView text = Sheet.text(activity, value, 10, color, Sheet.MONO);
        text.setLetterSpacing(0.1f);
        return text;
    }

    private static TextView tag(Activity activity, String value) {
        TextView tag = mono(activity, value, Sheet.MUTED);
        tag.setPadding(Sheet.px(activity, 10), Sheet.px(activity, 12), Sheet.px(activity, 8), Sheet.px(activity, 12));
        return tag;
    }

    private static TextView button(Activity activity, String value, View.OnClickListener click) {
        TextView button = tag(activity, value);
        button.setTextSize(11);
        button.setTextColor(Sheet.SIGNAL);
        button.setOnClickListener(click);
        return button;
    }

    static String time(Activity activity, long at) {
        long now = System.currentTimeMillis();
        return at - now < 12 * 3600_000L ? DateFormat.getTimeFormat(activity).format(new Date(at)) : ReminderViews.when(activity, at);
    }

    private static JSONArray list(JSONObject data, String key) {
        JSONArray list = data.optJSONArray(key);
        return list == null ? new JSONArray() : list;
    }

    private static LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    static boolean copy(Activity activity, String text) {
        ClipboardManager clipboard = activity.getSystemService(ClipboardManager.class);
        if (clipboard == null) return false;
        clipboard.setPrimaryClip(ClipData.newPlainText("ReelSharing", text));
        Toast.makeText(activity, "Copied", Toast.LENGTH_SHORT).show();
        return true;
    }
}
