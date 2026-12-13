package dev.reelsharing.share;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Paint;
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
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.Locale;

/**
 * "Darkroom": ReelSharing's look on the phone. Near-black surfaces, warm off-white
 * type, and one signal colour (safety orange) for what you can act on. Labels and
 * counts are set in monospace like the edge print on a contact sheet.
 * Used by the share popups (bottom sheets) and the full app screens.
 */
final class Sheet {
    static final int BG = 0xFF0E0E0C;
    static final int SURFACE = 0xFF171715;
    static final int RAISED = 0xFF22211E;
    static final int LINE = 0xFF34322D;
    static final int TEXT = 0xFFF2EFE8;
    static final int MUTED = 0xFF9A968B;
    /** The one colour for what you can act on. The user picks it in Settings (Look.java); orange by default. */
    static int SIGNAL = 0xFFFF5A1F;

    static final int PRIMARY = 0;
    static final int SECONDARY = 1;
    static final int LINK = 2;

    /** Headlines: Sofia Sans Extra Condensed, bundled, because phones swap "sans-serif-condensed" for their own font. */
    static Typeface HEAD = Typeface.create("sans-serif-condensed", Typeface.BOLD);
    static Typeface HEAD_SEMI = HEAD;
    static final Typeface BOLD = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    static final Typeface BODY = Typeface.create("sans-serif", Typeface.NORMAL);
    static final Typeface MONO = Typeface.MONOSPACE;

    private final Activity activity;
    private final LinearLayout card;
    private final LinearLayout actions;
    private final TextView[] buttons = new TextView[3];
    private final Dialog dialog;
    private boolean cancelable = true;

    Sheet(Activity activity) {
        this.activity = activity;
        dialog = new Dialog(activity);
        card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(px(activity, 22), px(activity, 10), px(activity, 22), px(activity, 24));
        card.setBackground(top(SURFACE, px(activity, 24)));
        card.addView(handle(activity));
        actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.VERTICAL);
    }

    // ── Shared helpers (also used by the full-screen app) ─────────────────

    static int px(Context context, float dp) {
        return Math.round(dp * context.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable shape(int fill, float radius, int stroke, int strokeColor) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(radius);
        if (stroke > 0) drawable.setStroke(stroke, strokeColor);
        return drawable;
    }

    /** A sheet's background: rounded only along the top, flush with the bottom of the screen. */
    static GradientDrawable top(int fill, float radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadii(new float[]{radius, radius, radius, radius, 0, 0, 0, 0});
        return drawable;
    }

    /** The small bar at the top of a sheet that says it can be pulled down. */
    static View handle(Context context) {
        View bar = new View(context);
        bar.setBackground(shape(LINE, px(context, 9), 0, 0));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(px(context, 38), px(context, 4));
        params.gravity = Gravity.CENTER_HORIZONTAL;
        params.bottomMargin = px(context, 10);
        bar.setLayoutParams(params);
        bar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return bar;
    }

    static TextView text(Context context, CharSequence value, float sp, int color, Typeface face) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setTextColor(color);
        view.setTypeface(face);
        return view;
    }

    /** Monospace caps label with a small orange square, e.g. "■ YOUR VAULT". */
    static TextView label(Context context, String value, int color) {
        TextView label = text(context, "■  " + value.toUpperCase(Locale.ROOT), 11, color, MONO);
        label.setLetterSpacing(0.14f);
        if (color != SIGNAL) {
            android.text.SpannableString s = new android.text.SpannableString(label.getText());
            s.setSpan(new android.text.style.ForegroundColorSpan(SIGNAL), 0, 1, 0);
            label.setText(s);
        }
        return label;
    }

    /** Full-width button: orange fill (primary) or hairline outline (secondary). */
    static TextView button(Context context, String value, boolean primary, View.OnClickListener click) {
        TextView button = text(context, value, 15, primary ? BG : TEXT, BOLD);
        button.setGravity(Gravity.CENTER);
        button.setAllCaps(false);
        button.setPadding(px(context, 18), px(context, 14), px(context, 18), px(context, 14));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(primary ? 0x44000000 : 0x22F2EFE8),
                shape(primary ? SIGNAL : Color.TRANSPARENT, px(context, 12),
                        primary ? 0 : px(context, 1), LINE), null));
        button.setOnClickListener(click);
        return Motion.press(button);
    }

    /** A press shows as a soft light patch, clipped to these corners. */
    static RippleDrawable ripple(Context context, int radiusPx) {
        return new RippleDrawable(ColorStateList.valueOf(0x22F2EFE8), null, shape(0xFF000000, radiusPx, 0, 0));
    }

    static LinearLayout.LayoutParams wide(Context context, int topDp) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = px(context, topDp);
        return params;
    }

    // ── Bottom sheet builder ──────────────────────────────────────────────

    private int px(float dp) {
        return px(activity, dp);
    }

    /** Small label at the top of the sheet (the colour argument picks orange or quiet). */
    Sheet sticker(String value, int color) {
        TextView chip = label(activity, value, color == SIGNAL ? SIGNAL : MUTED);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = px(12);
        card.addView(chip, params);
        return this;
    }

    Sheet title(CharSequence value) {
        TextView title = text(activity, value, 27, TEXT, HEAD);
        title.setLineSpacing(0, 1.0f);
        card.addView(title, wide(activity, 12));
        return this;
    }

    Sheet message(CharSequence value) {
        TextView message = text(activity, value, 14.5f, 0xFFC9C5BB, BODY);
        message.setLineSpacing(px(2), 1f);
        card.addView(message, wide(activity, 6));
        return this;
    }

    Sheet view(View content) {
        // Straight under the handle when there is no title, as in the drawn sheets.
        card.addView(content, wide(activity, card.getChildCount() == 1 ? 0 : 16));
        return this;
    }

    Sheet primary(String value, Runnable action) {
        return add(PRIMARY, button(activity, value, true, v -> { dialog.dismiss(); action.run(); }));
    }

    Sheet secondary(String value, Runnable action) {
        return add(SECONDARY, button(activity, value, false, v -> { dialog.dismiss(); action.run(); }));
    }

    Sheet link(String value, Runnable action) {
        TextView link = text(activity, value, 14, MUTED, BOLD);
        link.setGravity(Gravity.CENTER);
        link.setPadding(0, px(12), 0, px(4));
        link.setOnClickListener(v -> { dialog.dismiss(); action.run(); });
        buttons[LINK] = link;
        actions.addView(link, wide(activity, 4));
        return this;
    }

    private Sheet add(int slot, TextView button) {
        buttons[slot] = button;
        actions.addView(button, wide(activity, actions.getChildCount() == 0 ? 0 : 10));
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
        if (actions.getChildCount() > 0) card.addView(actions, wide(activity, 22));
        // Pull the sheet down to close it, like tapping outside.
        FrameLayout root = new Gestures.SheetDrag(activity, dialog, card, cancelable, 0.6f);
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
            window.setDimAmount(0.6f);
            window.setWindowAnimations(R.style.SheetMotion);
        }
        return dialog;
    }

    // ── Reusable content blocks ────────────────────────────────────────────

    static View spinner(Context context, String value) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        ProgressBar bar = new ProgressBar(context);
        bar.setIndeterminateTintList(ColorStateList.valueOf(SIGNAL));
        row.addView(bar, new LinearLayout.LayoutParams(px(context, 30), px(context, 30)));
        TextView text = text(context, value, 15, TEXT, BOLD);
        text.setPadding(px(context, 14), 0, 0, 0);
        row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return row;
    }

    /** The shared link, shown as a quiet monospace strip. */
    static View linkChip(Context context, String link) {
        TextView chip = text(context, link, 12, MUTED, MONO);
        chip.setSingleLine(true);
        chip.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        chip.setPadding(px(context, 14), px(context, 11), px(context, 14), px(context, 11));
        chip.setBackground(shape(RAISED, px(context, 10), 0, 0));
        return chip;
    }

    /** Big orange check for "saved". */
    static View check(Context context) {
        TextView mark = text(context, "✓", 30, BG, HEAD);
        mark.setGravity(Gravity.CENTER);
        mark.setBackground(shape(SIGNAL, px(context, 14), 0, 0));
        FrameLayout holder = new FrameLayout(context);
        holder.addView(mark, new FrameLayout.LayoutParams(px(context, 60), px(context, 60), Gravity.START));
        return holder;
    }

    /** Edge-print counters: big monospace numbers over small caps labels. */
    static View stats(Context context, int[] counts, String[] labels) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < counts.length; i++) {
            LinearLayout cell = new LinearLayout(context);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setPadding(px(context, 12), px(context, 10), px(context, 12), px(context, 10));
            cell.setBackground(shape(Color.TRANSPARENT, px(context, 10), px(context, 1), LINE));
            TextView number = text(context, String.format(Locale.ROOT, "%02d", counts[i]), 22,
                    counts[i] > 0 && i == 1 ? SIGNAL : TEXT, MONO);
            TextView name = text(context, labels[i].toUpperCase(Locale.ROOT), 10, MUTED, MONO);
            name.setLetterSpacing(0.1f);
            cell.addView(number);
            cell.addView(name);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (i > 0) params.leftMargin = px(context, 8);
            row.addView(cell, params);
        }
        return row;
    }

    /** Called when a to-do is ticked; call {@code undo} if saving the tick failed. */
    interface Tick {
        void run(Runnable undo);
    }

    /** Called when a to-do is toggled; call {@code revert} if saving failed. */
    interface Toggle {
        void run(boolean done, Runnable revert);
    }

    /** One to-do that can only be ticked off (home lists). */
    static View todo(Context context, String action, String source, Tick onTick) {
        return todoToggle(context, action, source, false, (done, revert) -> {
            if (done) onTick.run(revert);
        }, true);
    }

    /** One to-do: square tick box + text (+ the save it belongs to). Toggles both ways. */
    static View todoToggle(Context context, String action, String source, boolean initiallyDone,
                           Toggle onToggle, boolean tickOnly) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(px(context, 14), px(context, 12), px(context, 14), px(context, 12));
        row.setBackground(shape(RAISED, px(context, 12), 0, 0));

        TextView box = text(context, "", 14, BG, HEAD);
        box.setGravity(Gravity.CENTER);
        row.addView(box, new LinearLayout.LayoutParams(px(context, 24), px(context, 24)));

        LinearLayout words = new LinearLayout(context);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(px(context, 14), 0, 0, 0);
        TextView main = text(context, action, 15, TEXT, BOLD);
        words.addView(main);
        if (source != null && !source.isEmpty()) {
            TextView from = text(context, source, 12, MUTED, BODY);
            from.setSingleLine(true);
            from.setEllipsize(TextUtils.TruncateAt.END);
            words.addView(from);
        }
        row.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        final int plainFlags = main.getPaintFlags();
        final boolean[] done = {initiallyDone};
        Runnable paint = () -> {
            box.setText(done[0] ? "✓" : "");
            box.setBackground(done[0] ? shape(SIGNAL, px(context, 6), 0, 0)
                    : shape(Color.TRANSPARENT, px(context, 6), px(context, 2), MUTED));
            main.setPaintFlags(done[0] ? plainFlags | Paint.STRIKE_THRU_TEXT_FLAG : plainFlags);
            main.setTextColor(done[0] ? MUTED : TEXT);
            box.setContentDescription((done[0] ? "Mark not done: " : "Mark done: ") + action);
        };
        View.OnClickListener[] click = new View.OnClickListener[1];
        click[0] = v -> {
            if (tickOnly && done[0]) return;
            row.setOnClickListener(null); // no double submits while saving
            done[0] = !done[0];
            paint.run();
            if (done[0]) Motion.pop(box);
            onToggle.run(done[0], () -> {
                done[0] = !done[0];
                paint.run();
                row.setOnClickListener(click[0]);
            });
            row.postDelayed(() -> { if (!(tickOnly && done[0])) row.setOnClickListener(click[0]); }, 600);
        };
        paint.run();
        row.setOnClickListener(click[0]);
        return row;
    }

    static LinearLayout column(Context context, int gapDp) {
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setShowDividers(LinearLayout.SHOW_DIVIDER_MIDDLE);
        GradientDrawable gap = new GradientDrawable();
        gap.setSize(1, px(context, gapDp));
        gap.setColor(Color.TRANSPARENT);
        column.setDividerDrawable(gap);
        return column;
    }

    // ── Skeleton loading ───────────────────────────────────────────────────

    /** A placeholder block where text or an image will be. widthDp 0 = full width. */
    static View bone(Context context, int widthDp, int heightDp, int radiusDp) {
        View bone = new View(context);
        bone.setBackground(shape(RAISED, px(context, radiusDp), 0, 0));
        bone.setLayoutParams(new LinearLayout.LayoutParams(
                widthDp == 0 ? ViewGroup.LayoutParams.MATCH_PARENT : px(context, widthDp), px(context, heightDp)));
        bone.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return bone;
    }

    /** Lines of placeholder text, the last one shorter, like a real paragraph. */
    static LinearLayout boneLines(Context context, int lines, int heightDp, int gapDp, int lastWidthDp) {
        LinearLayout column = column(context, gapDp);
        for (int i = 0; i < lines; i++) {
            column.addView(bone(context, i == lines - 1 ? lastWidthDp : 0, heightDp, 4));
        }
        return column;
    }

    /**
     * A slow "breathing" pulse that says the page is alive, not stuck. One animator per
     * skeleton; it stops when the view leaves the screen. Honours the system
     * "remove animations" setting (the animator then just holds still).
     */
    static void pulse(View view) {
        ObjectAnimator breathe = ObjectAnimator.ofFloat(view, View.ALPHA, 1f, 0.42f);
        breathe.setDuration(850);
        breathe.setRepeatMode(ValueAnimator.REVERSE);
        breathe.setRepeatCount(ValueAnimator.INFINITE);
        breathe.setInterpolator(new AccelerateDecelerateInterpolator());
        view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {
                if (!breathe.isStarted()) breathe.start();
            }

            @Override public void onViewDetachedFromWindow(View v) {
                breathe.cancel();
                v.setAlpha(1f);
            }
        });
        if (view.isAttachedToWindow()) breathe.start();
    }
}
