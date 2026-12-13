package dev.reelsharing.share;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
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
        swipeAway(bar);
        current = bar;
        hide = Snack::dismiss;
        MAIN.postDelayed(hide, undo == null ? 2500 : 5000);
    }

    /** Flick the bar sideways to send it off early; a short drag springs it back. */
    @SuppressLint("ClickableViewAccessibility")
    private static void swipeAway(View bar) {
        float[] start = new float[1];
        bar.setOnTouchListener((v, e) -> {
            float dx = e.getRawX() - start[0];
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    start[0] = e.getRawX();
                    if (hide != null) MAIN.removeCallbacks(hide);   // hold it while it's being touched
                    return true;
                case MotionEvent.ACTION_MOVE:
                    v.setTranslationX(dx);
                    v.setAlpha(1f - Math.min(1f, Math.abs(dx) / v.getWidth()));
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (Math.abs(dx) > v.getWidth() / 3f) {
                        v.animate().translationX(Math.signum(dx) * v.getWidth()).alpha(0f).setDuration(150)
                                .withEndAction(() -> { if (current == v) dismiss(); }).start();
                    } else {
                        v.animate().translationX(0).alpha(1f).setDuration(300).setInterpolator(Motion.SPRING).start();
                        if (hide != null) MAIN.postDelayed(hide, 2500);
                    }
                    return true;
                default:
                    return true;
            }
        });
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
