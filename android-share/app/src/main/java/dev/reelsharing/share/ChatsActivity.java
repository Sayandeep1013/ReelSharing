package dev.reelsharing.share;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Earlier chats: the phone's, and those from another phone once the server answers. */
public final class ChatsActivity extends Activity {
    private ReelClient client;
    private ChatStore store;
    private Screen screen;
    private JSONArray remote;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        client = new ReelClient(getApplicationContext());
        store = new ChatStore(this);
        screen = new Screen(this);
        render();
        load();
    }

    private void load() {
        ReelClient.FETCH.execute(() -> {
            try {
                JSONArray chats = client.chat(new JSONObject().put("action", "chats")).optJSONArray("chats");
                ui(() -> {
                    remote = chats;
                    render();
                });
            } catch (Exception e) {
                android.util.Log.w("ReelSharing", "Chat: only this phone's chats: " + e.getMessage());
            }
        });
    }

    private void render() {
        screen.clear();
        screen.add(Headers.back(this, "BACK"), 0);
        screen.add(Sheet.text(this, "Earlier chats", 30, Sheet.TEXT, Sheet.HEAD), 18);

        Map<String, ChatStore.Summary> all = new HashMap<>();
        for (ChatStore.Summary s : store.chats()) all.put(s.id, s);
        for (int i = 0; remote != null && i < remote.length(); i++) {
            JSONObject chat = remote.optJSONObject(i);
            if (chat == null || all.containsKey(chat.optString("id"))) continue;
            ChatStore.Summary s = new ChatStore.Summary();
            s.id = chat.optString("id");
            s.title = chat.optString("title", "Chat");
            s.at = Times.parse(chat.optString("updated_at"));
            all.put(s.id, s);
        }
        List<ChatStore.Summary> sorted = new ArrayList<>(all.values());
        Collections.sort(sorted, (a, b) -> Long.compare(b.at, a.at));
        if (sorted.isEmpty()) {
            screen.add(Sheet.text(this, "Nothing asked yet.", 15, Sheet.MUTED, Sheet.BODY), 14);
            return;
        }
        LinearLayout list = Sheet.column(this, 8);
        for (ChatStore.Summary s : sorted) {
            LinearLayout row = Sheet.column(this, 4);
            row.setPadding(Sheet.px(this, 14), Sheet.px(this, 12), Sheet.px(this, 14), Sheet.px(this, 12));
            row.setBackground(Sheet.shape(Sheet.SURFACE, Sheet.px(this, 12), 0, 0));
            TextView title = Sheet.text(this, s.title, 15, Sheet.TEXT, Sheet.BOLD);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(title);
            row.addView(ChatViews.mono(this,
                    (System.currentTimeMillis() - s.at < DateUtils.MINUTE_IN_MILLIS ? "Just now"
                            : DateUtils.getRelativeTimeSpanString(s.at).toString()).toUpperCase(Locale.getDefault()), Sheet.MUTED));
            row.setOnClickListener(v -> {
                startActivity(new Intent(this, ChatActivity.class).putExtra(ChatActivity.EXTRA_CHAT, s.id)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP));
                finish();
            });
            row.setOnLongClickListener(v -> {
                confirm(s);
                return true;
            });
            list.addView(row);
        }
        screen.add(list, 20);
        screen.add(ChatViews.mono(this, "LONG-PRESS A CHAT TO DELETE IT", Sheet.MUTED), 14);
        TextView clear = Sheet.text(this, "Delete all chats", 14, Sheet.SIGNAL, Sheet.BOLD);
        clear.setPadding(0, Sheet.px(this, 14), 0, Sheet.px(this, 14));
        clear.setOnClickListener(v -> confirm(null));
        screen.add(clear, 10);
    }

    /** null: all of them. */
    private void confirm(ChatStore.Summary chat) {
        Dialogs.show(this, new Sheet(this).sticker("Delete", Sheet.SIGNAL)
                .title(chat == null ? "Delete all chats?" : "Delete this chat?")
                .message("Your saves, to-dos and what I know about you stay. This can't be undone.")
                .primary("Delete", () -> delete(chat))
                .secondary("Keep", () -> { })
                .create());
    }

    private void delete(ChatStore.Summary chat) {
        ReelClient.FETCH.execute(() -> {
            try {
                client.chat(chat == null ? new JSONObject().put("action", "clear_chats")
                        : new JSONObject().put("action", "delete_chat").put("id", chat.id));
                if (chat == null) store.clear(); else store.delete(chat.id);
                ui(() -> {
                    remote = null;
                    render();
                    load();
                });
            } catch (Exception e) {
                ui(() -> Toast.makeText(this, "Couldn't delete. Check your connection.", Toast.LENGTH_SHORT).show());
            }
        });
    }

    private void ui(Runnable op) {
        runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) op.run(); });
    }

    @Override protected void onDestroy() {
        Dialogs.closeAll(this);
        super.onDestroy();
    }
}
