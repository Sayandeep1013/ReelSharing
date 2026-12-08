package dev.reelsharing.share;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/**
 * ReelSharing's own look for the phone app: vibrant, minimal, a little funky.
 * White bottom sheets over whatever app you were in, electric violet + hot pink
 * + lime + sun accents, chunky pills and a tilted "sticker" label.
 */
final class Sheet {
    static final int INK = 0xFF14121F;
    static final int MUTED = 0xFF6E6A7C;
    static final int PAPER = 0xFFFFFFFF;
    static final int TINT = 0xFFF1ECFF;
    static final int VIOLET = 0xFF6B3BFF;
    static final int PINK = 0xFFFF3D7F;
    static final int LIME = 0xFFC8FF2E;
    static final int SUN = 0xFFFFD23F;

    static final int PRIMARY = 0;
    static final int SECONDARY = 1;
    static final int LINK = 2;

    private static final Typeface HEAVY = Typeface.create("sans-serif-black", Typeface.NORMAL);
    private static final Typeface BOLD = Typeface.create("sans-serif", Typeface.BOLD);

    private final Activity activity;
    private final float density;
    private final LinearLayout card;
    private final LinearLayout actions;
    private final TextView[] buttons = new TextView[3];
    private final Dialog dialog;
    private boolean cancelable = true;

    Sheet(Activity activity) {
        this.activity = activity;
        this.density = activity.getResources().getDisplayMetrics().density;
        dialog = new Dialog(activity);
        card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(px(24), px(22), px(24), px(20));
        card.setBackground(shape(PAPER, px(30), 0, 0));
        card.setElevation(px(8));
        actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.VERTICAL);
    }

    int px(float value) {
        return Math.round(value * density);
    }

    static GradientDrawable shape(int fill, float radius, int stroke, int strokeColor) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(radius);
        if (stroke > 0) drawable.setStroke(stroke, strokeColor);
        return drawable;
    }

    private TextView text(CharSequence value, float sp, int color, Typeface face) {
        TextView view = new TextView(activity);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setTextColor(color);
        view.setTypeface(face);
        return view;
    }

    private LinearLayout.LayoutParams wide(int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = px(top);
        return params;
    }

    /** Small tilted label at the top of the sheet. */
    Sheet sticker(String label, int color) {
        TextView chip = text(label.toUpperCase(java.util.Locale.ROOT), 11, color == VIOLET || color == PINK ? PAPER : INK, BOLD);
        chip.setLetterSpacing(0.12f);
        chip.setPadding(px(12), px(6), px(12), px(6));
        chip.setBackground(shape(color, px(99), px(2), INK));
        chip.setRotation(-3f);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = px(14);
        params.leftMargin = px(2);
        card.addView(chip, params);
        return this;
    }

    Sheet title(CharSequence value) {
        TextView title = text(value, 26, INK, HEAVY);
        title.setLineSpacing(0, 1.05f);
        card.addView(title, wide(0));
        return this;
    }

    Sheet message(CharSequence value) {
        TextView message = text(value, 15, MUTED, Typeface.DEFAULT);
        message.setLineSpacing(px(2), 1f);
        card.addView(message, wide(8));
        return this;
    }

    Sheet view(View content) {
        card.addView(content, wide(16));
        return this;
    }

    Sheet primary(String label, Runnable action) {
        return button(PRIMARY, label, VIOLET, PAPER, 0, action);
    }

    Sheet secondary(String label, Runnable action) {
        return button(SECONDARY, label, PAPER, INK, px(2), action);
    }

    Sheet link(String label, Runnable action) {
        TextView link = text(label, 14, MUTED, BOLD);
        link.setGravity(Gravity.CENTER);
        link.setPadding(0, px(12), 0, px(4));
        link.setOnClickListener(v -> { dialog.dismiss(); action.run(); });
        buttons[LINK] = link;
        actions.addView(link, wide(4));
        return this;
    }

    private Sheet button(int slot, String label, int fill, int ink, int stroke, Runnable action) {
        TextView pill = text(label, 16, ink, BOLD);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(px(20), px(15), px(20), px(15));
        pill.setBackground(new RippleDrawable(ColorStateList.valueOf(fill == VIOLET ? 0x55FFFFFF : 0x226B3BFF),
                shape(fill, px(99), stroke, INK), null));
        pill.setOnClickListener(v -> { dialog.dismiss(); action.run(); });
        buttons[slot] = pill;
        actions.addView(pill, wide(actions.getChildCount() == 0 ? 0 : 10));
        return this;
    }

    Sheet cancelable(boolean value) {
        cancelable = value;
        return this;
    }

    TextView button(int slot) {
        return buttons[slot];
    }

    Dialog create() {
        if (actions.getChildCount() > 0) card.addView(actions, wide(22));
        FrameLayout root = new FrameLayout(activity);
        root.setPadding(px(10), px(10), px(10), px(14));
        root.addView(card, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(root);
        dialog.setCancelable(cancelable);
        dialog.setCanceledOnTouchOutside(cancelable);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setGravity(Gravity.BOTTOM);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(0.45f);
        }
        return dialog;
    }

    // ── Reusable content blocks ────────────────────────────────────────────

    static View spinner(Activity activity, String label) {
        Kit kit = new Kit(activity);
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        ProgressBar bar = new ProgressBar(activity);
        bar.setIndeterminateTintList(ColorStateList.valueOf(VIOLET));
        row.addView(bar, new LinearLayout.LayoutParams(kit.px(36), kit.px(36)));
        TextView text = kit.text(label, 16, INK, BOLD);
        text.setPadding(kit.px(14), 0, 0, 0);
        row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return row;
    }

    /** The shared link, shown as a quiet monospace chip. */
    static View linkChip(Activity activity, String link) {
        Kit kit = new Kit(activity);
        TextView chip = kit.text(link, 13, INK, Typeface.MONOSPACE);
        chip.setSingleLine(true);
        chip.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        chip.setPadding(kit.px(14), kit.px(11), kit.px(14), kit.px(11));
        chip.setBackground(shape(TINT, kit.px(16), 0, 0));
        return chip;
    }

    /** Big lime check for "saved". */
    static View check(Activity activity) {
        Kit kit = new Kit(activity);
        TextView mark = kit.text("✓", 34, INK, HEAVY);
        mark.setGravity(Gravity.CENTER);
        mark.setBackground(shape(LIME, kit.px(99), kit.px(3), INK));
        FrameLayout holder = new FrameLayout(activity);
        holder.addView(mark, new FrameLayout.LayoutParams(kit.px(72), kit.px(72), Gravity.START));
        return holder;
    }

    /** A row of colourful counters, e.g. "3 new · 5 to do". */
    static View stats(Activity activity, String[] labels, int[] colors) {
        Kit kit = new Kit(activity);
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < labels.length; i++) {
            TextView pill = kit.text(labels[i], 13, colors[i] == VIOLET || colors[i] == PINK ? PAPER : INK, BOLD);
            pill.setPadding(kit.px(12), kit.px(7), kit.px(12), kit.px(7));
            pill.setBackground(shape(colors[i], kit.px(99), kit.px(2), INK));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.rightMargin = kit.px(8);
            row.addView(pill, params);
        }
        return row;
    }

    /** Called when a to-do is ticked; call {@code undo} if saving the tick failed. */
    interface Tick {
        void run(Runnable undo);
    }

    /** One to-do: round tick box + text + the save it belongs to. */
    static View todo(Activity activity, String action, String source, Tick onTick) {
        Kit kit = new Kit(activity);
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(kit.px(12), kit.px(10), kit.px(12), kit.px(10));
        row.setBackground(shape(TINT, kit.px(18), 0, 0));

        TextView box = kit.text("", 16, INK, HEAVY);
        box.setGravity(Gravity.CENTER);
        box.setBackground(shape(PAPER, kit.px(99), kit.px(2), INK));
        box.setContentDescription("Mark done: " + action);
        row.addView(box, new LinearLayout.LayoutParams(kit.px(28), kit.px(28)));

        LinearLayout words = new LinearLayout(activity);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(kit.px(12), 0, 0, 0);
        TextView main = kit.text(action, 15, INK, BOLD);
        TextView from = kit.text(source, 12, MUTED, Typeface.DEFAULT);
        from.setSingleLine(true);
        from.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(main);
        words.addView(from);
        row.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        final int plainFlags = main.getPaintFlags();
        View.OnClickListener[] tick = new View.OnClickListener[1];
        Runnable undo = () -> {
            box.setText("");
            box.setBackground(shape(PAPER, kit.px(99), kit.px(2), INK));
            main.setPaintFlags(plainFlags);
            main.setTextColor(INK);
            box.setOnClickListener(tick[0]);
        };
        tick[0] = v -> {
            box.setOnClickListener(null); // no double submits while saving
            box.setText("✓");
            box.setBackground(shape(LIME, kit.px(99), kit.px(2), INK));
            main.setPaintFlags(plainFlags | android.graphics.Paint.STRIKE_THRU_TEXT_FLAG);
            main.setTextColor(MUTED);
            onTick.run(undo);
        };
        box.setOnClickListener(tick[0]);
        return row;
    }

    static LinearLayout column(Activity activity, int gapDp) {
        LinearLayout column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setShowDividers(LinearLayout.SHOW_DIVIDER_MIDDLE);
        GradientDrawable gap = new GradientDrawable();
        gap.setSize(1, Math.round(gapDp * activity.getResources().getDisplayMetrics().density));
        gap.setColor(Color.TRANSPARENT);
        column.setDividerDrawable(gap);
        return column;
    }

    /** Sizing + text helpers for the static blocks (no Dialog needed). */
    private static final class Kit {
        private final Activity activity;
        private final float density;

        Kit(Activity activity) {
            this.activity = activity;
            this.density = activity.getResources().getDisplayMetrics().density;
        }

        int px(float value) {
            return Math.round(value * density);
        }

        TextView text(CharSequence value, float sp, int color, Typeface face) {
            TextView view = new TextView(activity);
            view.setText(value);
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
            view.setTextColor(color);
            view.setTypeface(face);
            return view;
        }
    }
}
