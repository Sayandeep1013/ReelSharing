package dev.reelsharing.share;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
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
            TextView n = Sheet.text(activity, count, 14, Sheet.MUTED, Sheet.MONO);
            n.setPadding(Sheet.px(activity, 8), 0, 0, 0);
            row.addView(n);
        }
        row.setOnClickListener(click);
        return Motion.pressRow(row);
    }

    /** With "value ›" at the end: something that opens a page. */
    static LinearLayout link(Activity activity, String icon, String title, String sub, String value, View.OnClickListener click) {
        LinearLayout row = base(activity, icon, title, sub);
        if (value != null && !value.isEmpty()) {
            TextView v = Sheet.text(activity, value, 14, Sheet.MUTED, Sheet.BODY);
            v.setPadding(Sheet.px(activity, 8), 0, Sheet.px(activity, 2), 0);
            row.addView(v);
        }
        row.addView(Icons.view(activity, "chevron-right", Sheet.MUTED, 18),
                new LinearLayout.LayoutParams(Sheet.px(activity, 18), Sheet.px(activity, 18)));
        row.setOnClickListener(click);
        return Motion.pressRow(row);
    }

    static LinearLayout toggle(Activity activity, String icon, String title, String sub, boolean on, Flip flip) {
        LinearLayout row = base(activity, icon, title, sub);
        View knob = new View(activity);
        LinearLayout track = new LinearLayout(activity);
        track.setPadding(Sheet.px(activity, 3), Sheet.px(activity, 3), Sheet.px(activity, 3), Sheet.px(activity, 3));
        track.addView(knob, new LinearLayout.LayoutParams(Sheet.px(activity, 22), Sheet.px(activity, 22)));
        row.addView(track, new LinearLayout.LayoutParams(Sheet.px(activity, 48), Sheet.px(activity, 28)));
        boolean[] state = {on};
        // The knob slides (stretching a little as it goes) and the track's colour blends, instead of jumping.
        float travel = Sheet.px(activity, 48 - 6 - 22);
        GradientDrawable trackFill = Sheet.shape(on ? Sheet.SIGNAL : Sheet.LINE, Sheet.px(activity, 99), 0, 0);
        GradientDrawable knobFill = Sheet.shape(on ? Sheet.BG : Sheet.TEXT, Sheet.px(activity, 11), 0, 0);
        track.setGravity(Gravity.START);
        track.setBackground(trackFill);
        knob.setBackground(knobFill);
        knob.setTranslationX(on ? travel : 0);
        Runnable paint = () -> {
            boolean now = state[0];
            knob.setScaleX(1.35f);
            knob.animate().translationX(now ? travel : 0).scaleX(1f).setDuration(340).setInterpolator(Motion.SPRING).start();
            blend(trackFill, now ? Sheet.LINE : Sheet.SIGNAL, now ? Sheet.SIGNAL : Sheet.LINE);
            blend(knobFill, now ? Sheet.TEXT : Sheet.BG, now ? Sheet.BG : Sheet.TEXT);
        };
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

    /** Fade a shape's fill from one colour to another. */
    private static void blend(GradientDrawable shape, int from, int to) {
        ValueAnimator colour = ValueAnimator.ofArgb(from, to);
        colour.setDuration(200);
        colour.addUpdateListener(a -> shape.setColor((int) a.getAnimatedValue()));
        colour.start();
    }

    /** A row of choices where one is picked. */
    static LinearLayout segments(Activity activity, String[] options, String current, Pick pick) {
        LinearLayout row = new LinearLayout(activity);
        row.setPadding(Sheet.px(activity, 3), Sheet.px(activity, 3), Sheet.px(activity, 3), Sheet.px(activity, 3));
        row.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(activity, 11), 0, 0));
        for (String option : options) {
            boolean on = option.equals(current);
            TextView b = Sheet.text(activity, option, 14, on ? Sheet.BG : Sheet.MUTED, on ? Sheet.BOLD : Sheet.BODY);
            b.setGravity(Gravity.CENTER);
            b.setSingleLine(true);
            b.setPadding(Sheet.px(activity, 4), Sheet.px(activity, 8), Sheet.px(activity, 4), Sheet.px(activity, 8));
            b.setBackground(on ? Sheet.shape(Sheet.TEXT, Sheet.px(activity, 9), 0, 0) : Sheet.ripple(activity, Sheet.px(activity, 9)));
            b.setSelected(on);
            b.setOnClickListener(v -> {
                buzz(v);
                pick.picked(option);
            });
            Motion.press(b, 0.94f);
            row.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        return row;
    }

    /** A label over something (segments, colour swatches), flat on the page like the rows around it. */
    static LinearLayout box(Activity activity, String label, View content) {
        LinearLayout box = Sheet.column(activity, 11);
        box.setPadding(0, Sheet.px(activity, 13), 0, Sheet.px(activity, 15));
        box.addView(Sheet.text(activity, label, 15, Sheet.TEXT, Sheet.BODY));
        box.addView(content);
        return box;
    }

    /** Rows one under the other, a faint line between each two, as in the mockup's lists. */
    static LinearLayout list(Activity activity) {
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setShowDividers(LinearLayout.SHOW_DIVIDER_MIDDLE);
        android.graphics.drawable.GradientDrawable line = new android.graphics.drawable.GradientDrawable();
        line.setSize(1, 1);
        line.setColor(0xFF262520);
        list.setDividerDrawable(line);
        return list;
    }

    /** A section title in a list page: Sofia, white. */
    static TextView heading(Activity activity, String title, int topDp) {
        TextView h = Sheet.text(activity, title, 22, Sheet.TEXT, Sheet.HEAD);
        h.setPadding(0, Sheet.px(activity, topDp), 0, Sheet.px(activity, 6));
        if (android.os.Build.VERSION.SDK_INT >= 28) h.setAccessibilityHeading(true);
        return h;
    }

    static void buzz(View view) {
        if (Look.vibrate(view.getContext())) view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
    }

    private static LinearLayout base(Activity activity, String icon, String title, String sub) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Sheet.px(activity, 54));
        row.setPadding(0, Sheet.px(activity, 8), 0, Sheet.px(activity, 8));
        row.setBackground(Sheet.ripple(activity, Sheet.px(activity, 12)));
        row.addView(Icons.view(activity, icon, Sheet.MUTED, 22), new LinearLayout.LayoutParams(Sheet.px(activity, 22), Sheet.px(activity, 22)));
        LinearLayout words = new LinearLayout(activity);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(Sheet.px(activity, 15), 0, Sheet.px(activity, 8), 0);
        TextView main = Sheet.text(activity, title, 15, Sheet.TEXT, Sheet.BODY);
        main.setSingleLine(true);
        main.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(main);
        if (sub != null && !sub.isEmpty()) {
            TextView small = Sheet.text(activity, sub, 13, Sheet.MUTED, Sheet.BODY);
            words.addView(small);
        }
        row.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.setContentDescription(sub == null ? title : title + ". " + sub);
        return row;
    }
}
