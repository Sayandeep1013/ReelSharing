package dev.reelsharing.share;

import android.app.Activity;
import android.graphics.Insets;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.content.res.ColorStateList;

/** Full-screen Darkroom page: a scrolling column that keeps clear of the system bars. */
final class Screen {
    final ScrollView scroll;
    final LinearLayout column;
    private final Activity activity;
    private final Gestures.PageRoot root;

    Screen(Activity activity) {
        this(activity, null, null);
    }

    /** With bars that stay put above and below the scrolling part (the chat's header and its message box). */
    Screen(Activity activity, View header, View footer) {
        this.activity = activity;
        Gestures.PageRoot root = new Gestures.PageRoot(activity);
        this.root = root;
        root.setBackgroundColor(Sheet.BG);
        scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        // Stretch at the ends even when the page fits the screen (the Ask page, a short chat):
        // the page gives under your finger and springs back instead of feeling nailed down.
        scroll.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
        column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        int side = Sheet.px(activity, 20);
        column.setPadding(side, side, side, side);
        scroll.addView(column, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout frame = new LinearLayout(activity);
        frame.setOrientation(LinearLayout.VERTICAL);
        if (header != null) frame.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        frame.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        if (footer != null) frame.addView(footer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(frame, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // Solid strip behind the status bar so the list doesn't scroll under the clock.
        View scrim = new View(activity);
        scrim.setBackgroundColor(Sheet.BG);
        root.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, Gravity.TOP));
        // Android 15+ draws apps edge to edge: pad the content clear of status/nav bars.
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            int top;
            int bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
                top = bars.top;
                bottom = bars.bottom;
            } else {
                top = legacyTop(insets);
                bottom = legacyBottom(insets);
            }
            column.setPadding(side, (header == null ? top : 0) + Sheet.px(activity, 12),
                    side, (footer == null ? bottom : 0) + Sheet.px(activity, 28));
            if (header != null) header.setPadding(side, top + Sheet.px(activity, 4), side, Sheet.px(activity, 4));
            if (footer != null) footer.setPadding(side, Sheet.px(activity, 8), side, bottom + Sheet.px(activity, 10));
            ViewGroup.LayoutParams strip = scrim.getLayoutParams();
            if (strip.height != top) {
                strip.height = top;
                scrim.setLayoutParams(strip);
            }
            return insets;
        });
        activity.setContentView(root);
    }

    @SuppressWarnings("deprecation")
    private static int legacyTop(WindowInsets insets) {
        return insets.getSystemWindowInsetTop();
    }

    @SuppressWarnings("deprecation")
    private static int legacyBottom(WindowInsets insets) {
        return insets.getSystemWindowInsetBottom();
    }

    /** Swipe sideways between tabs on this page. */
    void pager(Gestures.Pager pager) {
        root.pager(scroll, pager);
    }

    /** Ease the page in from one side: +1 from the right (the next tab), -1 from the left, 0 not at all. */
    void slideIn(int dir) {
        Gestures.slideIn(scroll, dir);
    }

    /** Undo a swipe-away at once (coming back to this screen). */
    void settle() {
        Gestures.reset(scroll);
    }

    void clear() {
        column.removeAllViews();
    }

    void add(View view, int topDp) {
        column.addView(view, Sheet.wide(activity, topDp));
    }

    /** Centered spinner with a line of text, for first loads. */
    void loading(String message) {
        clear();
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        ProgressBar bar = new ProgressBar(activity);
        bar.setIndeterminateTintList(ColorStateList.valueOf(Sheet.SIGNAL));
        box.addView(bar, new LinearLayout.LayoutParams(Sheet.px(activity, 34), Sheet.px(activity, 34)));
        android.widget.TextView text = Sheet.text(activity, message, 14, Sheet.MUTED, Sheet.MONO);
        text.setGravity(Gravity.CENTER);
        text.setPadding(0, Sheet.px(activity, 16), 0, 0);
        box.addView(text);
        column.addView(box, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Sheet.px(activity, 420)));
    }
}
