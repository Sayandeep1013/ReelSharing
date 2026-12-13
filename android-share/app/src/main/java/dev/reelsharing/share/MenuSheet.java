package dev.reelsharing.share;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

/** The menu from the top right: everything that isn't a tab, with counts, in three groups. */
final class MenuSheet {
    private MenuSheet() {}

    static void show(Activity activity) {
        Vault vault = Vault.get(activity);
        JSONArray notes = vault.ready() ? vault.notes() : new JSONArray();
        JSONArray collections = vault.ready() ? vault.collections() : new JSONArray();
        int saves = Wrapped.counted(notes);
        Dialog[] dialog = new Dialog[1];
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);

        LinearLayout first = group(activity);
        first.addView(Rows.item(activity, "square-check-big", "To-dos", null, count(Todos.open(notes).size()),
                go(dialog, () -> activity.startActivity(new Intent(activity, TodosActivity.class)))));
        first.addView(Rows.item(activity, "bell", "Reminders", null, count(Todos.reminded(notes).size()),
                go(dialog, () -> activity.startActivity(new Intent(activity, TodosActivity.class)
                        .putExtra(TodosActivity.EXTRA_REMINDERS, true)))));
        first.addView(Rows.item(activity, "folder", "Collections", null, count(collections.length()),
                go(dialog, () -> collections(activity, collections))));
        first.addView(Rows.item(activity, "history", "Earlier chats", null, count(new ChatStore(activity).chats().size()),
                go(dialog, () -> activity.startActivity(new Intent(activity, ChatsActivity.class)))));
        list.addView(first);

        LinearLayout second = group(activity);
        second.addView(Rows.item(activity, "orbit", "What you're into", null, null,
                go(dialog, () -> Nav.go(activity, Nav.YOU))));
        second.addView(Rows.item(activity, "brain", "What I know about you", null, null,
                go(dialog, () -> activity.startActivity(new Intent(activity, MemoryActivity.class)))));
        int left = Wrapped.MIN_SAVES - saves;
        second.addView(Rows.item(activity, "film", "Reel Wrapped",
                left > 0 ? left + (left == 1 ? " more save and it's ready" : " more saves and it's ready") : "Your month in reels",
                null, go(dialog, () -> {
                    if (left > 0) Toast.makeText(activity, "Save " + left + " more to open it", Toast.LENGTH_SHORT).show();
                    else activity.startActivity(new Intent(activity, WrappedActivity.class));
                })));
        list.addView(rule(activity));
        list.addView(second);

        LinearLayout third = group(activity);
        third.addView(Rows.item(activity, "external-link", "Open on the web", null, null,
                go(dialog, () -> Tabs.open(activity, ReelClient.WEB + "/dashboard"))));
        third.addView(Rows.item(activity, "settings", "Settings", UpdateNotice.available(activity) ? "An update is ready" : null, null,
                go(dialog, () -> activity.startActivity(new Intent(activity, SettingsActivity.class)))));
        list.addView(rule(activity));
        list.addView(third);

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(list);
        dialog[0] = Dialogs.show(activity, new Sheet(activity).view(scroll).create());
    }

    private static String count(int n) {
        return n > 0 ? String.valueOf(n) : null;
    }

    private static View.OnClickListener go(Dialog[] dialog, Runnable then) {
        return v -> {
            Dialogs.dismiss(dialog[0]);
            then.run();
        };
    }

    static LinearLayout group(Activity activity) {
        LinearLayout group = new LinearLayout(activity);
        group.setOrientation(LinearLayout.VERTICAL);
        group.setPadding(0, Sheet.px(activity, 8), 0, Sheet.px(activity, 8));
        return group;
    }

    /** The line between two groups. */
    private static View rule(Activity activity) {
        View line = new View(activity);
        line.setBackgroundColor(Sheet.LINE);
        line.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        return line;
    }

    /** Every collection, each opening its page; and the way to sort saves in your own words. */
    private static void collections(Activity activity, JSONArray collections) {
        Dialog[] dialog = new Dialog[1];
        LinearLayout group = group(activity);
        for (int i = 0; i < collections.length(); i++) {
            JSONObject c = collections.optJSONObject(i);
            if (c == null) continue;
            int n = c.optInt("count");
            String id = c.optString("id");
            group.addView(Rows.item(activity, "folder", CollectionViews.displayName(c), null, count(n),
                    go(dialog, () -> CollectionActivity.open(activity, id))));
        }
        group.addView(Rows.item(activity, "sparkles", "Organise", "Tell it how to sort your saves", null,
                go(dialog, () -> CollectionViews.command(activity, () -> { }))));
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(group);
        dialog[0] = Dialogs.show(activity, new Sheet(activity).title("Collections").view(scroll).create());
    }
}
