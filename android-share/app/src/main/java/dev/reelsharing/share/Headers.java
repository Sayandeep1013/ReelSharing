package dev.reelsharing.share;

import android.app.Activity;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The line at the top of a page: the app's name and the menu on tabs, a back arrow everywhere else. */
final class Headers {
    private Headers() {}

    /** Back arrow alone (the page's own title follows below it). {@code where} is read out to TalkBack. */
    static View back(Activity activity, String where) {
        return titled(activity, null);
    }

    /** Back arrow and the page's name, on one line. */
    static LinearLayout titled(Activity activity, String title) {
        LinearLayout bar = row(activity);
        View back = Icons.button(activity, "arrow-left", "Back", v -> activity.finish());
        bar.addView(back, new LinearLayout.LayoutParams(Sheet.px(activity, 44), Sheet.px(activity, 44)));
        if (title != null) {
            TextView name = Sheet.text(activity, title, 25, Sheet.TEXT, Sheet.HEAD);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            name.setPadding(Sheet.px(activity, 6), 0, 0, 0);
            bar.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        return bar;
    }

    /** On Home, Saves, Ask and You: the mark, the name, any extra buttons, then the menu. */
    static LinearLayout top(Activity activity, View... extras) {
        LinearLayout bar = row(activity);
        ImageView mark = Icons.view(activity, "mark", Sheet.SIGNAL, 22);
        bar.addView(mark, new LinearLayout.LayoutParams(Sheet.px(activity, 22), Sheet.px(activity, 22)));
        TextView name = Sheet.text(activity, "ReelSharing", 22, Sheet.TEXT, Sheet.HEAD);
        name.setPadding(Sheet.px(activity, 8), 0, 0, 0);
        bar.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        for (View extra : extras) if (extra != null) bar.addView(extra);
        bar.addView(Icons.button(activity, "menu", "Menu", v -> MenuSheet.show(activity)));
        return bar;
    }

    private static LinearLayout row(Activity activity) {
        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setMinimumHeight(Sheet.px(activity, 48));
        return bar;
    }
}
