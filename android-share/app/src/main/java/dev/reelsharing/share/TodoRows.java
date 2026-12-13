package dev.reelsharing.share;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.graphics.Color;
import android.graphics.Paint;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * One to-do that can be swiped: right and left do what Settings says (Done, Remind me, Open or nothing).
 * Only the box ticks it; tapping the words opens the save, so a stray tap never finishes anything.
 */
final class TodoRows {
    private TodoRows() {}

    @SuppressLint("ClickableViewAccessibility")
    static View row(Activity activity, Todos.Item item, Runnable changed) {
        String right = Look.right(activity), left = Look.left(activity);
        FrameLayout frame = new FrameLayout(activity);
        frame.setBackground(Sheet.shape(Sheet.LINE, Sheet.px(activity, 13), 0, 0));
        frame.setClipToOutline(true);

        LinearLayout under = new LinearLayout(activity);
        under.setGravity(Gravity.CENTER_VERTICAL);
        under.setPadding(Sheet.px(activity, 18), 0, Sheet.px(activity, 18), 0);
        View rightLabel = label(activity, right, false);
        View leftLabel = label(activity, left, true);
        under.addView(rightLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        under.addView(leftLabel);
        frame.addView(under, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout top = new LinearLayout(activity);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(Sheet.px(activity, 6), Sheet.px(activity, 11), Sheet.px(activity, 14), Sheet.px(activity, 11));
        top.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(activity, 13), 0, 0));
        FrameLayout tick = new FrameLayout(activity);
        View box = new View(activity);
        box.setBackground(Sheet.shape(Color.TRANSPARENT, Sheet.px(activity, 7), Sheet.px(activity, 2), Sheet.MUTED));
        tick.addView(box, new FrameLayout.LayoutParams(Sheet.px(activity, 23), Sheet.px(activity, 23), Gravity.CENTER));
        ImageView mark = Icons.view(activity, "check", Sheet.BG, 15);
        mark.setVisibility(View.INVISIBLE);
        tick.addView(mark);
        tick.setContentDescription("Finish: " + item.text());
        top.addView(tick, new LinearLayout.LayoutParams(Sheet.px(activity, 44), Sheet.px(activity, 44)));

        LinearLayout words = new LinearLayout(activity);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(Sheet.px(activity, 8), 0, Sheet.px(activity, 8), 0);
        TextView main = Sheet.text(activity, item.text(), 15, Sheet.TEXT, Sheet.BOLD);
        main.setMaxLines(2);
        main.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(main);
        long remind = Times.parse(item.note.optString("remind_at", null));
        TextView from = Sheet.text(activity, remind >= 0 ? "Reminder " + ReminderViews.when(activity, remind) : Labels.title(item.note),
                12.5f, remind >= 0 ? Sheet.SIGNAL : Sheet.MUTED, Sheet.BODY);
        from.setSingleLine(true);
        from.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(from);
        top.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        top.addView(cover(activity, item));
        frame.addView(top, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Runnable finish = () -> {
            box.setBackground(Sheet.shape(Sheet.SIGNAL, Sheet.px(activity, 7), 0, 0));
            mark.setVisibility(View.VISIBLE);
            main.setPaintFlags(main.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
            main.setTextColor(Sheet.MUTED);
            Rows.buzz(frame);
            Vault.get(activity).setActionDone(item.noteId(), item.actionId(), true);
            Snack.show(activity, "Done", () -> {
                Vault.get(activity).setActionDone(item.noteId(), item.actionId(), false);
                changed.run();
            });
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(changed, 600);   // let the tick show first
        };
        tick.setOnClickListener(v -> { tick.setOnClickListener(null); finish.run(); });
        top.setOnClickListener(v -> NoteActivity.open(activity, item.noteId()));

        Gestures.keepOff(top);   // the page doesn't change tab while you swipe a to-do
        // Swiping: the row follows the finger; past a third of its width it does the side's action.
        int slop = ViewConfiguration.get(activity).getScaledTouchSlop();
        float[] start = new float[2];
        boolean[] dragging = {false};
        top.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    start[0] = e.getRawX();
                    start[1] = e.getRawY();
                    dragging[0] = false;
                    return false;   // taps still reach the row and the box
                case MotionEvent.ACTION_MOVE: {
                    float dx = e.getRawX() - start[0], dy = e.getRawY() - start[1];
                    if (!dragging[0] && Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                        dragging[0] = true;
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                        v.setPressed(false);
                        v.cancelLongPress();
                    }
                    if (dragging[0]) {
                        boolean allowed = Look.NOTHING.equals(dx > 0 ? right : left) ? false : true;
                        v.setTranslationX(allowed ? dx : dx * 0.15f);
                        rightLabel.setAlpha(dx > 0 ? Math.min(1f, dx / (v.getWidth() / 3f)) : 0f);
                        leftLabel.setAlpha(dx < 0 ? Math.min(1f, -dx / (v.getWidth() / 3f)) : 0f);
                        return true;
                    }
                    return false;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (!dragging[0]) return false;
                    dragging[0] = false;
                    float dx = v.getTranslationX();
                    String action = dx > 0 ? right : left;
                    boolean far = Math.abs(dx) > v.getWidth() / 3f && e.getActionMasked() == MotionEvent.ACTION_UP;
                    if (far && Look.DONE.equals(action)) {
                        v.animate().translationX(Math.signum(dx) * v.getWidth()).setDuration(160)
                                .withEndAction(finish).start();
                    } else {
                        v.animate().translationX(0).setDuration(220).start();
                        rightLabel.setAlpha(0f);
                        leftLabel.setAlpha(0f);
                        if (far) act(activity, action, item, changed, finish);
                    }
                    return true;
            }
            return false;
        });
        rightLabel.setAlpha(0f);
        leftLabel.setAlpha(0f);

        // TalkBack: the swipes as actions.
        top.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.todo_done, "Done"));
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.todo_remind, "Remind me"));
            }

            @Override public boolean performAccessibilityAction(View host, int action, android.os.Bundle args) {
                if (action == R.id.todo_done) { finish.run(); return true; }
                if (action == R.id.todo_remind) { ReminderViews.pick(activity, item.noteId(), changed); return true; }
                return super.performAccessibilityAction(host, action, args);
            }
        });
        top.setContentDescription(item.text() + ". From " + Labels.title(item.note));
        return frame;
    }

    static void act(Activity activity, String action, Todos.Item item, Runnable changed, Runnable finish) {
        Rows.buzz(activity.getWindow().getDecorView());
        if (Look.DONE.equals(action)) finish.run();
        else if (Look.REMIND.equals(action)) ReminderViews.pick(activity, item.noteId(), changed);
        else if (Look.OPEN.equals(action)) NoteActivity.open(activity, item.noteId());
    }

    private static View label(Activity activity, String action, boolean end) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL | (end ? Gravity.END : Gravity.START));
        String icon = Look.DONE.equals(action) ? "check" : Look.REMIND.equals(action) ? "bell" : Look.OPEN.equals(action) ? "play" : "x";
        int color = Look.DONE.equals(action) ? Sheet.SIGNAL : Sheet.TEXT;
        TextView words = Sheet.text(activity, action, 14, color, Sheet.BOLD);
        ImageView glyph = Icons.view(activity, icon, color, 18);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(Sheet.px(activity, 18), Sheet.px(activity, 18));
        if (end) {
            words.setPadding(0, 0, Sheet.px(activity, 6), 0);
            row.addView(words);
            row.addView(glyph, size);
        } else {
            row.addView(glyph, size);
            words.setPadding(Sheet.px(activity, 6), 0, 0, 0);
            row.addView(words);
        }
        return row;
    }

    private static View cover(Activity activity, Todos.Item item) {
        ImageView cover = new ImageView(activity);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackground(Sheet.shape(Sheet.LINE, Sheet.px(activity, 6), 0, 0));
        cover.setClipToOutline(true);
        cover.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        String url = Labels.cover(item.note);
        if (url != null) Images.load(cover, url, Sheet.px(activity, 48));
        cover.setLayoutParams(new LinearLayout.LayoutParams(Sheet.px(activity, 36), Sheet.px(activity, 48)));
        return cover;
    }
}
