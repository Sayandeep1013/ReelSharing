package dev.reelsharing.share;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** A short message along the bottom that can carry "Undo". One at a time per screen. */
final class Snack {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static View current;
    private static Runnable hide;

    private Snack() {}

    static void show(Activity activity, String text, Runnable undo) {
        ViewGroup content = activity.findViewById(android.R.id.content);
        if (content == null) return;
        dismiss();
        LinearLayout bar = new LinearLayout(activity);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Sheet.px(activity, 16), Sheet.px(activity, 6), Sheet.px(activity, 6), Sheet.px(activity, 6));
        bar.setMinimumHeight(Sheet.px(activity, 48));
        bar.setBackground(Sheet.shape(Sheet.TEXT, Sheet.px(activity, 14), 0, 0));
        bar.setElevation(Sheet.px(activity, 6));
        TextView words = Sheet.text(activity, text, 14, Sheet.BG, Sheet.BOLD);
        bar.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (undo != null) {
            TextView button = Sheet.text(activity, "Undo", 14, Sheet.BG, Sheet.BOLD);
            button.setPadding(Sheet.px(activity, 14), Sheet.px(activity, 10), Sheet.px(activity, 14), Sheet.px(activity, 10));
            button.setBackground(Sheet.ripple(activity, Sheet.px(activity, 10)));
            button.setOnClickListener(v -> {
                dismiss();
                undo.run();
            });
            bar.addView(button);
        }
        bar.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        int side = Sheet.px(activity, 14);
        params.setMargins(side, 0, side, Sheet.px(activity, 96));   // above the tab bar and the gesture line
        bar.setAlpha(0f);
        bar.setTranslationY(Sheet.px(activity, 16));
        content.addView(bar, params);
        bar.animate().alpha(1f).translationY(0).setDuration(320).setInterpolator(Motion.SPRING).start();
        current = bar;
        hide = Snack::dismiss;
        MAIN.postDelayed(hide, undo == null ? 2500 : 5000);
    }

    static void dismiss() {
        if (hide != null) MAIN.removeCallbacks(hide);
        hide = null;
        View bar = current;
        current = null;
        if (bar == null || !(bar.getParent() instanceof ViewGroup)) return;
        // Sink and fade away instead of vanishing.
        bar.animate().cancel();
        bar.animate().alpha(0f).translationY(Sheet.px(bar.getContext(), 12)).setDuration(160).setInterpolator(Motion.OUT)
                .withEndAction(() -> {
                    if (bar.getParent() instanceof ViewGroup) ((ViewGroup) bar.getParent()).removeView(bar);
                }).start();
    }
}
