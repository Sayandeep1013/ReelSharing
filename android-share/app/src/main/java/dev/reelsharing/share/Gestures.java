package dev.reelsharing.share;

import android.annotation.SuppressLint;
import android.app.Dialog;
import android.content.Context;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.animation.AccelerateInterpolator;
import android.widget.FrameLayout;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Drags that follow the finger: pull a sheet down to close it, swipe the main page sideways to
 * the next tab. Both track the finger 1:1, then either finish the move or spring back.
 */
final class Gestures {
    private Gestures() {}

    /** Views that own their sideways drags (the card pile, swipeable to-dos): the page never steals them. */
    private static final Set<View> KEEP_OFF = Collections.newSetFromMap(new WeakHashMap<>());

    static <T extends View> T keepOff(T view) {
        KEEP_OFF.add(view);
        return view;
    }

    private interface Test {
        boolean test(View view);
    }

    /** Is there a view under the screen point (x, y), inside {@code root}, that passes {@code test}? */
    private static boolean under(View root, float x, float y, Test test) {
        if (root.getVisibility() != View.VISIBLE) return false;
        int[] at = new int[2];
        root.getLocationOnScreen(at);
        if (x < at[0] || y < at[1] || x > at[0] + root.getWidth() || y > at[1] + root.getHeight()) return false;
        if (test.test(root)) return true;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                if (under(group.getChildAt(i), x, y, test)) return true;
            }
        }
        return false;
    }

    private static float dp(Context context, float value) {
        return value * context.getResources().getDisplayMetrics().density;
    }

    // ── Sheets: pull down to close ─────────────────────────────────────────

    /**
     * A sheet's root. Pull the card down and it follows your finger, the dim behind it lifting as it goes;
     * let go past a third of the way (or flick) and it slides away, else it springs back.
     * Pulling up stretches it a little, into the headroom above the card.
     */
    @SuppressLint("ViewConstructor")
    static final class SheetDrag extends FrameLayout {
        static final int HEADROOM_DP = 28;
        private final Dialog dialog;
        private final View card;
        private final boolean cancelable;
        private final int slop;
        private final float dim;
        private VelocityTracker velocity;
        private float downX, downY;
        private boolean dragging;

        SheetDrag(Context context, Dialog dialog, View card, boolean cancelable, float dim) {
            super(context);
            this.dialog = dialog;
            this.card = card;
            this.cancelable = cancelable;
            this.dim = dim;
            this.slop = ViewConfiguration.get(context).getScaledTouchSlop();
            setPadding(0, (int) dp(context, HEADROOM_DP), 0, 0);
            setClipToPadding(false);
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent e) {
            if (!cancelable) return false;
            track(e);
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                downX = e.getRawX();
                downY = e.getRawY();
                dragging = false;
                return false;
            }
            if (e.getActionMasked() == MotionEvent.ACTION_MOVE && !dragging) {
                float dy = e.getRawY() - downY, dx = e.getRawX() - downX;
                // Down, mostly vertical, and nothing under the finger that would rather scroll up first.
                if (dy > slop && dy > Math.abs(dx) * 1.2f
                        && !under(card, downX, downY, v -> v.canScrollVertically(-1))) {
                    dragging = true;
                    downY = e.getRawY();   // follow from here, without a jump
                    card.animate().cancel();
                    return true;
                }
            }
            return dragging;
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent e) {
            if (!cancelable) return super.onTouchEvent(e);
            track(e);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX();
                    downY = e.getRawY();
                    dragging = false;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dy = e.getRawY() - downY;
                    if (!dragging && Math.abs(dy) > slop) {
                        dragging = true;
                        card.animate().cancel();
                    }
                    if (dragging) follow(dy);
                    return true;
                }
                case MotionEvent.ACTION_UP:
                    if (dragging) release(e.getRawY() - downY);
                    else if (e.getY() < card.getTop()) dialog.cancel();   // a tap in the headroom: as outside
                    finishTracking();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    if (dragging) settle();
                    finishTracking();
                    return true;
                default:
                    return true;
            }
        }

        private void follow(float dy) {
            int h = Math.max(1, card.getHeight());
            if (dy >= 0) {
                card.setScaleY(1f);
                card.setTranslationY(dy);
                setDim(1f - Math.min(1f, dy / h));
            } else {
                // Upward: stretch from the bottom edge, harder the further you pull.
                float pull = -dy;
                float room = dp(getContext(), HEADROOM_DP);
                float stretch = room * (1f - (float) Math.exp(-pull / (room * 3)));
                card.setTranslationY(0);
                card.setPivotY(h);
                card.setScaleY(1f + stretch / h);
                setDim(1f);
            }
        }

        private void release(float dy) {
            float vy = 0;
            if (velocity != null) {
                velocity.computeCurrentVelocity(1000);
                vy = velocity.getYVelocity();
            }
            boolean flick = vy > dp(getContext(), 900);
            if (dy > 0 && (dy > card.getHeight() / 3f || flick)) close();
            else settle();
        }

        private void settle() {
            dragging = false;
            card.animate().translationY(0).scaleY(1f).setDuration(320).setInterpolator(Motion.SPRING)
                    .setUpdateListener(a -> setDim(1f - Math.min(1f, card.getTranslationY() / Math.max(1, card.getHeight()))))
                    .start();
        }

        private void close() {
            dragging = false;
            float rest = card.getHeight() + dp(getContext(), HEADROOM_DP) - card.getTranslationY();
            long ms = (long) Math.max(110, Math.min(220, rest / dp(getContext(), 3)));
            card.animate().translationY(card.getHeight() + dp(getContext(), HEADROOM_DP)).setDuration(ms)
                    .setInterpolator(new AccelerateInterpolator(1.2f))
                    .setUpdateListener(a -> setDim(1f - Math.min(1f, card.getTranslationY() / Math.max(1, card.getHeight()))))
                    .withEndAction(() -> {
                        Window window = dialog.getWindow();
                        if (window != null) window.setWindowAnimations(0);   // already off screen: no second slide
                        dialog.cancel();
                    }).start();
        }

        private void setDim(float fraction) {
            Window window = dialog.getWindow();
            if (window != null) window.setDimAmount(dim * Math.max(0f, fraction));
        }

        private void track(MotionEvent e) {
            if (velocity == null) velocity = VelocityTracker.obtain();
            MotionEvent copy = MotionEvent.obtain(e);
            copy.setLocation(e.getRawX(), e.getRawY());
            velocity.addMovement(copy);
            copy.recycle();
        }

        private void finishTracking() {
            if (velocity != null) {
                velocity.recycle();
                velocity = null;
            }
        }
    }

    // ── The main page: swipe sideways between tabs ─────────────────────────

    /** What the page swipes between. {@code dir} is +1 for the next tab (finger moving left), -1 for the one before. */
    interface Pager {
        boolean can(int dir);

        /**
         * Show that tab now, without animating: the swipe does the motion. Return false when the tab is
         * another screen that was started instead (the You tab): then this page doesn't slide back in.
         */
        boolean go(int dir);
    }

    /**
     * The root of a {@link Screen}: when a {@link Pager} is set, a sideways drag on the page carries it
     * with your finger, and letting go far enough (or flicking) eases the next tab in from that side.
     * At the first and last tab the page only gives a little, like pulling on something elastic.
     */
    @SuppressLint("ViewConstructor")
    static final class PageRoot extends FrameLayout {
        private Pager pager;
        private View page;
        private final int slop;
        private VelocityTracker velocity;
        private float downX, downY;
        private boolean blocked, dragging;

        PageRoot(Context context) {
            super(context);
            slop = ViewConfiguration.get(context).getScaledTouchSlop();
        }

        void pager(View page, Pager pager) {
            this.page = page;
            this.pager = pager;
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent e) {
            if (pager == null || page == null) return false;
            track(e);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX();
                    downY = e.getRawY();
                    dragging = false;
                    blocked = !under(page, downX, downY, v -> v == page) || under(page, downX, downY, KEEP_OFF::contains);
                    return false;
                case MotionEvent.ACTION_MOVE: {
                    if (blocked || dragging) return dragging;
                    float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
                    if (Math.abs(dx) > slop * 1.5f && Math.abs(dx) > Math.abs(dy) * 2f) {
                        int toward = dx < 0 ? 1 : -1;
                        // Something under the finger scrolls sideways (a strip of chips): let it.
                        if (under(page, downX, downY, v -> v != page && v.canScrollHorizontally(toward))) {
                            blocked = true;
                            return false;
                        }
                        dragging = true;
                        downX = e.getRawX();   // start following from here, without a jump
                        page.animate().cancel();
                        return true;
                    }
                    return false;
                }
                default:
                    return dragging;
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent e) {
            if (!dragging) return super.onTouchEvent(e);
            track(e);
            float dx = e.getRawX() - downX;
            int dir = dx < 0 ? 1 : -1;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_MOVE:
                    follow(dx, pager.can(dir));
                    return true;
                case MotionEvent.ACTION_UP: {
                    float vx = 0;
                    if (velocity != null) {
                        velocity.computeCurrentVelocity(1000);
                        vx = velocity.getXVelocity();
                    }
                    boolean flick = Math.abs(vx) > dp(getContext(), 700) && Math.signum(vx) == Math.signum(dx);
                    if (pager.can(dir) && (Math.abs(dx) > getWidth() * 0.22f || flick)) turn(dir);
                    else settle();
                    dragging = false;
                    finishTracking();
                    return true;
                }
                case MotionEvent.ACTION_CANCEL:
                    settle();
                    dragging = false;
                    finishTracking();
                    return true;
                default:
                    return true;
            }
        }

        private void follow(float dx, boolean allowed) {
            float w = Math.max(1, getWidth());
            float offset = allowed ? dx : dx * 0.22f;   // nothing that way: just a little give
            page.setTranslationX(offset);
            page.setAlpha(1f - Math.min(0.45f, Math.abs(offset) / w * 0.7f));
        }

        private void settle() {
            page.animate().translationX(0).alpha(1f).setDuration(360).setInterpolator(Motion.SPRING).start();
        }

        private void turn(int dir) {
            float w = getWidth();
            page.animate().translationX(-dir * w * 0.42f).alpha(0f).setDuration(130)
                    .setInterpolator(new AccelerateInterpolator(1.1f))
                    .withEndAction(() -> {
                        if (pager.go(dir)) slideIn(page, dir);
                    }).start();
        }

        private void track(MotionEvent e) {
            if (velocity == null) velocity = VelocityTracker.obtain();
            MotionEvent copy = MotionEvent.obtain(e);
            copy.setLocation(e.getRawX(), e.getRawY());
            velocity.addMovement(copy);
            copy.recycle();
        }

        private void finishTracking() {
            if (velocity != null) {
                velocity.recycle();
                velocity = null;
            }
        }
    }

    /** Put a page back where it belongs, at once: after it slid away to make room for another screen. */
    static void reset(View page) {
        page.animate().cancel();
        page.setTranslationX(0);
        page.setAlpha(1f);
    }

    /** Ease a page in from the side it's coming from: +1 from the right (next tab), -1 from the left. */
    static void slideIn(View page, int dir) {
        if (dir == 0) return;
        page.animate().cancel();
        page.setTranslationX(dir * page.getWidth() * 0.3f);
        page.setAlpha(0f);
        page.animate().translationX(0).alpha(1f).setDuration(300).setInterpolator(Motion.OUT).start();
    }
}
