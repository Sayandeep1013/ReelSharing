package dev.reelsharing.share;

import android.app.Activity;
import android.content.Intent;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The bar along the bottom: Home, Saves, Ask, You. Home, Saves and Ask live in MainActivity; You is ProfileActivity. */
final class Nav {
    static final String HOME = "home", SAVES = "saves", ASK = "ask", YOU = "you";
    static final String EXTRA_TAB = "tab";
    private static final String[][] TABS = {
            {HOME, "house", "Home"}, {SAVES, "layout-grid", "Saves"}, {ASK, "message-circle", "Ask"}, {YOU, "user-round", "You"}};

    private Nav() {}

    static LinearLayout bar(Activity activity, String current) {
        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(Sheet.BG);
        for (String[] tab : TABS) {
            boolean on = tab[0].equals(current);
            LinearLayout cell = new LinearLayout(activity);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER);
            cell.setPadding(0, Sheet.px(activity, 8), 0, Sheet.px(activity, 8));
            cell.setBackground(Sheet.ripple(activity, Sheet.px(activity, 14)));
            // The tab you are on: a dark pill behind an orange icon, as in the mockup.
            ImageView icon = Icons.view(activity, tab[1], on ? Sheet.SIGNAL : Sheet.MUTED, 22);
            icon.setPadding(Sheet.px(activity, 18), Sheet.px(activity, 4), Sheet.px(activity, 18), Sheet.px(activity, 4));
            if (on) icon.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(activity, 99), 0, 0));
            cell.addView(icon, new LinearLayout.LayoutParams(Sheet.px(activity, 58), Sheet.px(activity, 30)));
            TextView name = Sheet.text(activity, tab[2], 12, on ? Sheet.TEXT : Sheet.MUTED, on ? Sheet.BOLD : Sheet.BODY);
            name.setPadding(0, Sheet.px(activity, 3), 0, 0);
            name.setGravity(Gravity.CENTER_HORIZONTAL);
            cell.addView(name);
            cell.setContentDescription(tab[2]);
            cell.setSelected(on);
            final String target = tab[0];
            cell.setOnClickListener(v -> go(activity, target));
            Motion.press(cell, 0.9f);
            bar.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        View rule = new View(activity);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        rule.setBackgroundColor(Sheet.LINE);
        box.addView(rule, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        box.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.setBackgroundColor(Sheet.BG);
        return box;
    }

    /** Switch tabs with a cross-fade, not a slide: it should feel like one screen changing, not a new page. */
    static void go(Activity from, String tab) {
        if (from instanceof MainActivity && !YOU.equals(tab)) {
            ((MainActivity) from).show(tab);
            return;
        }
        if (from instanceof ProfileActivity && YOU.equals(tab)) return;
        Intent intent = YOU.equals(tab)
                ? new Intent(from, ProfileActivity.class).putExtra(ProfileActivity.EXTRA_TAB, true)
                : new Intent(from, MainActivity.class).putExtra(EXTRA_TAB, tab)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        from.startActivity(intent);
        from.overridePendingTransition(R.anim.tab_in, R.anim.tab_out);   // a quick cross-fade, not a slide
        if (from instanceof ProfileActivity) {
            from.finish();
            from.overridePendingTransition(R.anim.tab_in, R.anim.tab_out);
        }
    }
}
