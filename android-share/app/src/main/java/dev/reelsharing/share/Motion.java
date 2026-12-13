package dev.reelsharing.share;

import android.annotation.SuppressLint;
import android.animation.TimeInterpolator;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;

/**
 * The app's small motions, in one place so they all feel alike: a soft squeeze when you press,
 * a springy settle when you let go, and content that eases in instead of jumping.
 * Every one is a view-property animation, so the phone's "Remove animations" setting
 * (animator duration scale 0) turns them all off by itself.
 */
final class Motion {
    /** Ease out with a little overshoot: things land and settle, like a spring. */
    static final TimeInterpolator SPRING = new OvershootInterpolator(2.2f);
    /** Quick, smooth start-fast-end-slow, for things that appear. */
    static final TimeInterpolator OUT = new PathInterpolator(0.2f, 0f, 0f, 1f);

    private Motion() {}

    /** Squeeze to {@code depth} while a finger is down, spring back on release. Taps and ripples still work. */
    @SuppressLint("ClickableViewAccessibility")
    static <T extends View> T press(T view, float depth) {
        view.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                v.animate().scaleX(depth).scaleY(depth).setDuration(110).setInterpolator(OUT).start();
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                v.animate().scaleX(1f).scaleY(1f).setDuration(320).setInterpolator(SPRING).start();
            }
            return false;
        });
        return view;
    }

    /** Buttons and tiles: a clear squeeze. */
    static <T extends View> T press(T view) {
        return press(view, 0.95f);
    }

    /** Full-width rows: a gentler squeeze, so a wide row doesn't look like it's shrinking away. */
    static <T extends View> T pressRow(T view) {
        return press(view, 0.985f);
    }

    /** A little pop: for a tick, a badge, anything that just became true. */
    static void pop(View view) {
        view.animate().cancel();
        view.setScaleX(0.6f);
        view.setScaleY(0.6f);
        view.animate().scaleX(1f).scaleY(1f).setDuration(340).setInterpolator(SPRING).start();
    }

    /** Ease a freshly built screen in: a short fade with a small rise, so a tab switch reads as one motion. */
    static void enter(View view) {
        view.animate().cancel();
        view.setAlpha(0f);
        view.setTranslationY(Sheet.px(view.getContext(), 10));
        view.animate().alpha(1f).translationY(0).setDuration(240).setInterpolator(OUT).start();
    }
}
