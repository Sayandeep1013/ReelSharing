package dev.reelsharing.share;

import android.content.Context;
import android.view.View;
import android.widget.LinearLayout;

/** A thin bar, filled for a part of its width. */
final class Bars {
    private Bars() {}

    static View of(Context context, float part, boolean loud) {
        float filled = Math.max(0, Math.min(1, part));
        LinearLayout track = new LinearLayout(context);
        track.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(context, 2), 0, 0));
        track.setWeightSum(1);
        View fill = new View(context);
        fill.setBackground(Sheet.shape(loud ? Sheet.SIGNAL : Sheet.TEXT, Sheet.px(context, 2), 0, 0));
        track.addView(fill, new LinearLayout.LayoutParams(0, Sheet.px(context, 4), filled));
        track.setMinimumHeight(Sheet.px(context, 4));
        track.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return track;
    }
}
