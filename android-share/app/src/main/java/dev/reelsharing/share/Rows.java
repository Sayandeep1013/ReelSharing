package dev.reelsharing.share;

import android.app.Activity;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Rows for menus and Settings: an icon, words, and a count, a value, a switch or nothing at the end. */
final class Rows {
    interface Pick {
        void picked(String value);
    }

    interface Flip {
        void flipped(boolean on);
    }

    private Rows() {}

    static LinearLayout item(Activity activity, String icon, String title, String sub, String count, View.OnClickListener click) {
        LinearLayout row = base(activity, icon, title, sub);
        if (count != null) {
            TextView n = Sheet.text(activity, count, 13, Sheet.MUTED, Sheet.MONO);
            n.setPadding(Sheet.px(activity, 8), 0, 0, 0);
            row.addView(n);
        }
        row.setOnClickListener(click);
        return row;
    }

    /** With "value ›" at the end: something that opens a page. */
    static LinearLayout link(Activity activity, String icon, String title, String sub, String value, View.OnClickListener click) {
        LinearLayout row = base(activity, icon, title, sub);
        if (value != null && !value.isEmpty()) {
            TextView v = Sheet.text(activity, value, 13, Sheet.MUTED, Sheet.BODY);
            v.setPadding(Sheet.px(activity, 8), 0, Sheet.px(activity, 2), 0);
            row.addView(v);
        }
        row.addView(Icons.view(activity, "chevron-right", Sheet.MUTED, 18),
                new LinearLayout.LayoutParams(Sheet.px(activity, 18), Sheet.px(activity, 18)));
        row.setOnClickListener(click);
        return row;
    }

    static LinearLayout toggle(Activity activity, String icon, String title, String sub, boolean on, Flip flip) {
        LinearLayout row = base(activity, icon, title, sub);
        View knob = new View(activity);
        LinearLayout track = new LinearLayout(activity);
        track.setPadding(Sheet.px(activity, 3), Sheet.px(activity, 3), Sheet.px(activity, 3), Sheet.px(activity, 3));
        track.addView(knob, new LinearLayout.LayoutParams(Sheet.px(activity, 18), Sheet.px(activity, 18)));
        row.addView(track, new LinearLayout.LayoutParams(Sheet.px(activity, 42), Sheet.px(activity, 24)));
        boolean[] state = {on};
        Runnable paint = () -> {
            track.setGravity(state[0] ? Gravity.END : Gravity.START);
            track.setBackground(Sheet.shape(state[0] ? Sheet.SIGNAL : Sheet.LINE, Sheet.px(activity, 12), 0, 0));
            knob.setBackground(Sheet.shape(state[0] ? Sheet.BG : Sheet.MUTED, Sheet.px(activity, 9), 0, 0));
        };
        paint.run();
        row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.Switch");
                info.setCheckable(true);
                info.setChecked(state[0]);
            }
        });
        row.setOnClickListener(v -> {
            state[0] = !state[0];
            paint.run();
            buzz(v);
            flip.flipped(state[0]);
        });
        return row;
    }

    /** A row of choices where one is picked. */
    static LinearLayout segments(Activity activity, String[] options, String current, Pick pick) {
        LinearLayout row = new LinearLayout(activity);
        row.setPadding(Sheet.px(activity, 3), Sheet.px(activity, 3), Sheet.px(activity, 3), Sheet.px(activity, 3));
        row.setBackground(Sheet.shape(Sheet.BG, Sheet.px(activity, 12), 0, 0));
        for (String option : options) {
            boolean on = option.equals(current);
            TextView b = Sheet.text(activity, option, 13, on ? Sheet.BG : Sheet.MUTED, on ? Sheet.BOLD : Sheet.BODY);
            b.setGravity(Gravity.CENTER);
            b.setSingleLine(true);
            b.setPadding(Sheet.px(activity, 6), Sheet.px(activity, 9), Sheet.px(activity, 6), Sheet.px(activity, 9));
            b.setBackground(on ? Sheet.shape(Sheet.TEXT, Sheet.px(activity, 9), 0, 0) : Sheet.ripple(activity, Sheet.px(activity, 9)));
            b.setSelected(on);
            b.setOnClickListener(v -> {
                buzz(v);
                pick.picked(option);
            });
            row.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        return row;
    }

    /** A labelled box holding something (segments, colour swatches). */
    static LinearLayout box(Activity activity, String label, View content) {
        LinearLayout box = Sheet.column(activity, 10);
        box.setPadding(Sheet.px(activity, 14), Sheet.px(activity, 12), Sheet.px(activity, 14), Sheet.px(activity, 14));
        box.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(activity, 14), 0, 0));
        box.addView(Sheet.text(activity, label, 14, Sheet.TEXT, Sheet.BOLD));
        box.addView(content);
        return box;
    }

    static void buzz(View view) {
        if (Look.vibrate(view.getContext())) view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
    }

    private static LinearLayout base(Activity activity, String icon, String title, String sub) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Sheet.px(activity, 54));
        row.setPadding(Sheet.px(activity, 14), Sheet.px(activity, 10), Sheet.px(activity, 14), Sheet.px(activity, 10));
        row.setBackground(Sheet.ripple(activity, Sheet.px(activity, 14)));
        row.addView(Icons.view(activity, icon, Sheet.TEXT, 20), new LinearLayout.LayoutParams(Sheet.px(activity, 20), Sheet.px(activity, 20)));
        LinearLayout words = new LinearLayout(activity);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(Sheet.px(activity, 14), 0, 0, 0);
        TextView main = Sheet.text(activity, title, 15, Sheet.TEXT, Sheet.BODY);
        main.setSingleLine(true);
        main.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(main);
        if (sub != null && !sub.isEmpty()) {
            TextView small = Sheet.text(activity, sub, 12, Sheet.MUTED, Sheet.BODY);
            small.setPadding(0, Sheet.px(activity, 2), 0, 0);
            words.addView(small);
        }
        row.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.setContentDescription(sub == null ? title : title + ". " + sub);
        return row;
    }
}
