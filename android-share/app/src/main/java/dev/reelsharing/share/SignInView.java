package dev.reelsharing.share;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The signed-out screen: an orange film strip drops in and settles, tipped like a bookmark left in a
 * book, over the words and Google's button. While the account is being opened the button becomes
 * five frames lighting in turn ("Getting your saves").
 */
final class SignInView {
    private SignInView() {}

    /** {@code busy}: signing in already, show the frames instead of the button. */
    static View make(Activity activity, int height, boolean busy, View.OnClickListener google) {
        FrameLayout root = new FrameLayout(activity);
        root.setClipChildren(true);
        root.setBackgroundColor(Sheet.BG);
        Strip strip = new Strip(activity, !busy);
        root.addView(strip, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout words = new LinearLayout(activity);
        words.setOrientation(LinearLayout.VERTICAL);
        int side = Sheet.px(activity, 6);
        words.setPadding(side, Sheet.px(activity, 120), side, Sheet.px(activity, 14));
        GradientDrawable fade = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.TRANSPARENT, Sheet.BG, Sheet.BG});
        words.setBackground(fade);
        TextView title = Sheet.text(activity, "Save the reel.\nKeep what’s in it.", 44, Sheet.TEXT, Sheet.HEAD);
        title.setLineSpacing(0, 0.92f);
        if (android.os.Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        words.addView(title);
        TextView lead = Sheet.text(activity, "Share a video. Get the summary, the to-dos and an answer when you ask.", 15, 0xFFC9C5BB, Sheet.BODY);
        lead.setLineSpacing(0, 1.2f);
        words.addView(lead, Sheet.wide(activity, 12));
        LinearLayout.LayoutParams action = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Sheet.px(activity, 54));
        action.topMargin = Sheet.px(activity, 24);
        words.addView(busy ? new Busy(activity) : googleButton(activity, google), action);
        root.addView(words, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        root.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height));
        return root;
    }

    /** Google's own look for its button: white, grey outline, the four-colour G beside the words. */
    static View googleButton(Context context, View.OnClickListener click) {
        LinearLayout button = new LinearLayout(context);
        button.setGravity(Gravity.CENTER);
        android.widget.ImageView g = new android.widget.ImageView(context);
        g.setImageResource(R.drawable.ic_google);
        g.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        button.addView(g, new LinearLayout.LayoutParams(Sheet.px(context, 20), Sheet.px(context, 20)));
        TextView words = new TextView(context);
        words.setText("Continue with Google");
        words.setTextColor(0xFF1F1F1F);
        words.setTextSize(15);
        words.setTypeface(Sheet.BOLD);
        words.setPadding(Sheet.px(context, 10), 0, 0, 0);
        words.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        button.addView(words);
        GradientDrawable face = new GradientDrawable();
        face.setColor(Color.WHITE);
        face.setCornerRadius(Sheet.px(context, 13));
        face.setStroke(Sheet.px(context, 1), 0xFF747775);
        button.setBackground(face);
        button.setForeground(Sheet.ripple(context, Sheet.px(context, 13)));
        button.setContentDescription("Continue with Google");
        button.setFocusable(true);
        button.setOnClickListener(click);
        return button;
    }

    /** The film strip. Drawn, so it stays sharp on every screen and costs no image. */
    static final class Strip extends View {
        private static final int[] COLOURS = {0xFF7A5BA8, 0xFF3F4FA8, 0xFF2D6A5C, 0xFFC2462E};
        private static final String[] ICONS = {"bookmark", "dumbbell", "map-pin", "chef-hat"};
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path tail = new Path();
        private final RectF box = new RectF();
        private final Drawable[] icons = new Drawable[ICONS.length];
        private float drop = 1;   // 0: high above and straight, 1: settled

        Strip(Context context, boolean animate) {
            super(context);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            for (int i = 0; i < ICONS.length; i++) icons[i] = Icons.drawable(context, ICONS[i], 0xFFF2E6C8);
            if (animate) {
                drop = 0;
                ValueAnimator fall = ValueAnimator.ofFloat(0, 1);
                fall.setDuration(900);
                fall.setInterpolator(new PathInterpolator(0.2f, 0.9f, 0.25f, 1.08f));
                fall.addUpdateListener(a -> { drop = (float) a.getAnimatedValue(); invalidate(); });
                post(fall::start);
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            // Laid out in units of a 200-wide strip, as in the design.
            float u = Math.min(getWidth() * 0.51f, Sheet.px(getContext(), 230)) / 200f;
            int windows = COLOURS.length;
            float run = windows * 163 + 8;
            canvas.save();
            canvas.translate(getWidth() / 2f, 0);
            float y = -196 + (-780 + 196) * (1 - drop);
            canvas.translate(0, y * u);
            canvas.rotate(-7 * drop);
            canvas.scale(u, u);
            canvas.translate(-100, 0);

            paint.setColor(Sheet.SIGNAL);
            canvas.drawRect(0, 0, 200, run, paint);
            tail.reset();   // the bookmark's notched end: the design's SVG path, 200 x 64
            tail.moveTo(0, run - 1);
            tail.lineTo(200, run - 1);
            tail.lineTo(200, run + 52);
            tail.cubicTo(200, run + 63, 190, run + 67, 181, run + 60);
            tail.lineTo(108, run + 8);
            tail.cubicTo(103, run + 4, 97, run + 4, 92, run + 8);
            tail.lineTo(19, run + 60);
            tail.cubicTo(10, run + 67, 0, run + 63, 0, run + 52);
            tail.close();
            canvas.drawPath(tail, paint);

            paint.setColor(Sheet.BG);
            for (float hole = 6; hole + 17 <= run; hole += 29) {
                box.set(10, hole, 25, hole + 17);
                canvas.drawRoundRect(box, 5, 5, paint);
                box.set(175, hole, 190, hole + 17);
                canvas.drawRoundRect(box, 5, 5, paint);
            }
            for (int i = 0; i < windows; i++) {
                float top = i * 163;
                box.set(34, top, 166, top + 150);
                paint.setColor(COLOURS[i]);
                canvas.drawRoundRect(box, 13, 13, paint);
                Drawable icon = icons[i];
                if (icon != null) {
                    icon.setBounds(80, (int) top + 53, 120, (int) top + 93);
                    icon.draw(canvas);
                }
            }
            canvas.restore();
        }
    }

    /** Five frames lighting one after another, and what is happening. */
    static final class Busy extends LinearLayout {
        private final View[] frames = new View[5];
        private final ValueAnimator clock = ValueAnimator.ofFloat(0, 1);

        Busy(Context context) {
            super(context);
            setGravity(Gravity.CENTER_VERTICAL);
            for (int i = 0; i < frames.length; i++) {
                View f = new View(context);
                f.setBackground(Sheet.shape(Sheet.LINE, Sheet.px(context, 3), 0, 0));
                LayoutParams p = new LayoutParams(Sheet.px(context, 13), Sheet.px(context, 18));
                p.rightMargin = Sheet.px(context, 5);
                addView(f, p);
                frames[i] = f;
            }
            TextView words = Sheet.text(context, "Getting your saves", 15, Sheet.MUTED, Sheet.BODY);
            words.setPadding(Sheet.px(context, 4), 0, 0, 0);
            addView(words);
            setContentDescription("Getting your saves");
            setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
            clock.setDuration(1500);
            clock.setRepeatCount(ValueAnimator.INFINITE);
            clock.addUpdateListener(a -> {
                float t = (float) a.getAnimatedValue();
                for (int i = 0; i < frames.length; i++) {
                    float at = (t - i * 0.1f + 1) % 1;   // each one a tenth later
                    boolean lit = at >= 0.3f && at <= 0.7f;
                    frames[i].getBackground().setTint(lit ? Sheet.SIGNAL : Sheet.LINE);
                }
            });
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            clock.start();
        }

        @Override protected void onDetachedFromWindow() {
            clock.cancel();
            super.onDetachedFromWindow();
        }
    }
}
