package dev.reelsharing.share;

import android.view.ViewTreeObserver;
import android.widget.ScrollView;

/** Keeps a page where it was across a redraw, so a tap lands on what you aimed at. */
final class Scrolls {
    private Scrolls() {}

    /** Scroll back to {@code y} after the redraw is laid out, before its first frame is drawn. */
    static void keep(ScrollView scroll, int y) {
        scroll.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                scroll.getViewTreeObserver().removeOnPreDrawListener(this);
                scroll.scrollTo(0, y);
                return true;
            }
        });
    }
}
