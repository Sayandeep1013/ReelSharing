package dev.reelsharing.share;

import android.app.Activity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The "←  BACK" line at the top of a page. */
final class Headers {
    private Headers() {}

    static View back(Activity activity, String where) {
        TextView back = Sheet.text(activity, "←  " + where, 12, Sheet.TEXT, Sheet.MONO);
        back.setLetterSpacing(0.12f);
        back.setPadding(0, Sheet.px(activity, 10), Sheet.px(activity, 20), Sheet.px(activity, 10));
        back.setContentDescription("Back");
        back.setOnClickListener(v -> activity.finish());
        LinearLayout bar = new LinearLayout(activity);
        bar.addView(back);
        return bar;
    }
}
