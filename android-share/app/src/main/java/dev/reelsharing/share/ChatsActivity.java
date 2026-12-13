package dev.reelsharing.share;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/**
 * Earlier chats: kept on the phone and in the account (ChatSync), so they work offline and match the website.
 * Pinned first, then by day, searchable; hold one to rename, pin or delete it.
 */
public final class ChatsActivity extends Activity {
    private ChatStore store;
    private Screen screen;
    private LinearLayout rows;
    private String query = "";

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        store = new ChatStore(this);
        screen = new Screen(this, Headers.titled(this, "Earlier chats"), null);
        screen.add(searchBox(), 4);
        rows = Sheet.column(this, 0);
        screen.add(rows, 0);
        TextView hint = Sheet.text(this, "Hold a chat to rename, pin or delete it.\nOn this phone and in your account.", 12, Sheet.MUTED, Sheet.BODY);
        hint.setGravity(Gravity.CENTER);
        screen.add(hint, 22);
        TextView clear = Sheet.text(this, "Delete all chats", 14, Sheet.SIGNAL, Sheet.BOLD);
        clear.setGravity(Gravity.CENTER);
        clear.setPadding(0, Sheet.px(this, 14), 0, Sheet.px(this, 14));
        clear.setOnClickListener(v -> confirm(null));
        screen.add(clear, 6);
    }

    @Override protected void onResume() {
        super.onResume();
        fill();
        ChatSync.soon(this, () -> { if (!isDestroyed()) fill(); });
    }

    @Override protected void onDestroy() {
        Dialogs.closeAll(this);
        super.onDestroy();
    }

    private View searchBox() {
        EditText box = new EditText(this);
        box.setHint("Search what was said");
        box.setHintTextColor(Sheet.MUTED);
        box.setTextColor(Sheet.TEXT);
        box.setTextSize(15);
        box.setSingleLine(true);
        box.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        android.graphics.drawable.Drawable glass = Icons.drawable(this, "search", Sheet.MUTED);
        glass.setBounds(0, 0, Sheet.px(this, 20), Sheet.px(this, 20));
        box.setCompoundDrawablesRelative(glass, null, null, null);
        box.setCompoundDrawablePadding(Sheet.px(this, 10));
        int pad = Sheet.px(this, 14);
        box.setPadding(pad, Sheet.px(this, 12), pad, Sheet.px(this, 12));
        box.setBackground(Sheet.shape(Sheet.SURFACE, Sheet.px(this, 12), Sheet.px(this, 1), Sheet.LINE));
        box.setContentDescription("Search your chats");
        box.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                query = s.toString().trim();
                fill();
            }
        });
        return box;
    }

    private void fill() {
        rows.removeAllViews();
        List<ChatStore.Summary> chats = query.isEmpty() ? store.chats() : store.search(query);
        if (chats.isEmpty()) {
            rows.addView(Sheet.text(this, query.isEmpty() ? "Nothing asked yet. Ask from the Ask tab." : "No chat says that. Try fewer words.",
                    15, Sheet.MUTED, Sheet.BODY), Sheet.wide(this, 18));
            return;
        }
        List<ChatStore.Summary> ordered = new ArrayList<>();
        if (query.isEmpty()) for (ChatStore.Summary s : chats) if (s.pinned) ordered.add(s);
        for (ChatStore.Summary s : chats) if (!query.isEmpty() || !s.pinned) ordered.add(s);
        String group = null;
        LinearLayout list = null;
        for (ChatStore.Summary s : ordered) {
            String g = s.pinned && query.isEmpty() ? "Pinned" : day(s.at);
            if (!g.equals(group)) {
                group = g;
                rows.addView(Sheet.text(this, g, 13, Sheet.MUTED, Sheet.BOLD), Sheet.wide(this, 22));
                list = Sheet.column(this, 8);
                rows.addView(list, Sheet.wide(this, 10));
            }
            list.addView(row(s));
        }
    }

    private View row(ChatStore.Summary s) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Sheet.px(this, 14), Sheet.px(this, 12), Sheet.px(this, 14), Sheet.px(this, 12));
        row.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(this, 14), 0, 0));
        row.setForeground(Sheet.ripple(this, Sheet.px(this, 14)));
        LinearLayout words = Sheet.column(this, 3);
        TextView title = Sheet.text(this, s.title, 15, Sheet.TEXT, Sheet.BOLD);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(title);
        String last = s.last == null ? "" : s.last.replace('\n', ' ').trim();
        if (!last.isEmpty()) {
            TextView preview = Sheet.text(this, last, 13, Sheet.MUTED, Sheet.BODY);
            preview.setSingleLine(true);
            preview.setEllipsize(TextUtils.TruncateAt.END);
            words.addView(preview);
        }
        row.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (s.pinned) row.addView(Icons.view(this, "pin", Sheet.MUTED, 16), new LinearLayout.LayoutParams(Sheet.px(this, 16), Sheet.px(this, 16)));
        row.setContentDescription(s.title + (s.pinned ? ", pinned" : "") + ". " + last);
        row.setOnClickListener(v -> startActivity(new Intent(this, ChatActivity.class).putExtra(ChatActivity.EXTRA_CHAT, s.id)));
        row.setOnLongClickListener(v -> {
            Rows.buzz(v);
            actions(s);
            return true;
        });
        return row;
    }

    /** Today, Yesterday, This week, or the month. */
    static String day(long at) {
        Calendar now = Calendar.getInstance();
        Calendar start = (Calendar) now.clone();
        start.set(Calendar.HOUR_OF_DAY, 0);
        start.set(Calendar.MINUTE, 0);
        start.set(Calendar.SECOND, 0);
        start.set(Calendar.MILLISECOND, 0);
        long today = start.getTimeInMillis();
        if (at >= today) return "Today";
        if (at >= today - 86_400_000L) return "Yesterday";
        if (at >= today - 6 * 86_400_000L) return "This week";
        Calendar then = Calendar.getInstance();
        then.setTimeInMillis(at);
        return android.text.format.DateFormat.format(then.get(Calendar.YEAR) == now.get(Calendar.YEAR) ? "MMMM" : "MMMM yyyy", at).toString();
    }

    private void actions(ChatStore.Summary s) {
        Dialog[] dialog = new Dialog[1];
        LinearLayout group = MenuSheet.group(this);
        group.addView(Rows.item(this, "pencil", "Rename", null, null, v -> { Dialogs.dismiss(dialog[0]); rename(s); }));
        group.addView(Rows.item(this, s.pinned ? "pin-off" : "pin", s.pinned ? "Unpin" : "Pin to the top", null, null, v -> {
            Dialogs.dismiss(dialog[0]);
            store.pin(s.id, !s.pinned);
            changed();
        }));
        group.addView(Rows.item(this, "trash-2", "Delete", null, null, v -> { Dialogs.dismiss(dialog[0]); confirm(s); }));
        dialog[0] = Dialogs.show(this, new Sheet(this).title(s.title).view(group).create());
    }

    private void rename(ChatStore.Summary s) {
        EditText name = CollectionViews.input(this, "A name for this chat");
        name.setText(s.title);
        name.setSelection(name.getText().length());
        name.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(120)});
        Dialog[] dialog = new Dialog[1];
        Runnable save = () -> {
            String typed = name.getText().toString().trim();
            if (typed.isEmpty()) return;
            Dialogs.dismiss(dialog[0]);
            store.rename(s.id, typed);
            changed();
        };
        name.setOnEditorActionListener((v, id, e) -> { save.run(); return true; });
        LinearLayout box = Sheet.column(this, 12);
        box.addView(name);
        box.addView(Sheet.button(this, "Save", true, v -> save.run()));
        dialog[0] = new Sheet(this).title("Rename chat").view(box).link("Cancel", () -> { }).create();
        CollectionViews.withKeyboard(dialog[0]);
        Dialogs.show(this, dialog[0]);
    }

    /** null: all of them. */
    private void confirm(ChatStore.Summary chat) {
        Dialogs.show(this, new Sheet(this).sticker("Delete", Sheet.SIGNAL)
                .title(chat == null ? "Delete all chats?" : "Delete this chat?")
                .message("From this phone and your account. Your saves, to-dos and what I know about you stay.")
                .primary("Delete", () -> {
                    if (chat != null) store.delete(chat.id);
                    else for (ChatStore.Summary s : store.chats()) store.delete(s.id);
                    changed();
                })
                .secondary("Keep", () -> { })
                .create());
    }

    /** Shown at once; sent now if there's a connection, else with the next sync. */
    private void changed() {
        fill();
        ChatSync.soon(this, () -> { if (!isDestroyed()) fill(); });
    }
}
