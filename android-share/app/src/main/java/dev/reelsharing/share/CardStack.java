package dev.reelsharing.share;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Home's pile of saves: right is done, left is "not now" (back of the pile), up is "remind me", a tap opens it.
 * Saves already done are left out. The pile's order lasts while the app is open.
 */
final class CardStack {
    private static final List<String> ORDER = new ArrayList<>();
    private static final int SHOWN = 3;

    private final Activity activity;
    private final Runnable changed;
    private final FrameLayout deck;
    private final List<JSONObject> saves = new ArrayList<>();
    private boolean busy;
    private int cardHeight;

    private CardStack(Activity activity, Runnable changed) {
        this.activity = activity;
        this.changed = changed;
        deck = new FrameLayout(activity);
        deck.setClipChildren(false);
        deck.setClipToPadding(false);
    }

    /** The pile and its four buttons, or nothing when every save is done. */
    static View of(Activity activity, JSONArray notes, Runnable changed) {
        CardStack stack = new CardStack(activity, changed);
        stack.load(notes);
        if (stack.saves.isEmpty()) return null;
        LinearLayout box = Sheet.column(activity, 14);
        box.setClipChildren(false);
        int width = activity.getResources().getDisplayMetrics().widthPixels - Sheet.px(activity, 40);
        int height = Math.min(Math.round(width * 1.12f), Math.round(activity.getResources().getDisplayMetrics().heightPixels * 0.52f));
        stack.deck.setPadding(0, Sheet.px(activity, 26), 0, 0);
        stack.cardHeight = height;
        box.addView(stack.deck, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height + Sheet.px(activity, 26)));
        box.addView(stack.buttons());
        stack.draw();
        return box;
    }

    /** Ready saves not done yet: never opened first, newest first within each. Keeps the pile's order. */
    private void load(JSONArray notes) {
        List<JSONObject> fresh = new ArrayList<>(), seen = new ArrayList<>();
        for (int i = 0; notes != null && i < notes.length(); i++) {
            JSONObject note = notes.optJSONObject(i);
            if (note == null || !Recap.isOpen(note)) continue;
            ("new".equals(note.optString("user_state", "new")) ? fresh : seen).add(note);
        }
        fresh.addAll(seen);
        List<String> ids = new ArrayList<>();
        for (JSONObject n : fresh) ids.add(n.optString("id"));
        ORDER.retainAll(ids);
        for (int i = ids.size() - 1; i >= 0; i--) if (!ORDER.contains(ids.get(i))) ORDER.add(0, ids.get(i));   // new saves on top
        for (String id : ORDER) for (JSONObject n : fresh) if (n.optString("id").equals(id)) saves.add(n);
    }

    private View buttons() {
        LinearLayout row = new LinearLayout(activity);
        row.addView(button("x", "Not now", false, v -> fling(-1, 0)), weight());
        row.addView(button("bell", "Remind me", false, v -> fling(0, -1)), weight());
        row.addView(button("check", "Done", true, v -> fling(1, 0)), weight());
        row.addView(button("shuffle", "Shuffle", false, v -> shuffle()), weight());
        return row;
    }

    private LinearLayout.LayoutParams weight() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        p.leftMargin = Sheet.px(activity, 3);
        p.rightMargin = Sheet.px(activity, 3);
        return p;
    }

    private View button(String icon, String name, boolean main, View.OnClickListener click) {
        LinearLayout b = new LinearLayout(activity);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setGravity(Gravity.CENTER);
        b.setPadding(0, Sheet.px(activity, 10), 0, Sheet.px(activity, 10));
        b.setBackground(main ? Sheet.shape(Sheet.SIGNAL, Sheet.px(activity, 14), 0, 0)
                : Sheet.shape(Sheet.RAISED, Sheet.px(activity, 14), 0, 0));
        b.setForeground(Sheet.ripple(activity, Sheet.px(activity, 14)));
        int color = main ? Sheet.BG : Sheet.TEXT;
        b.addView(Icons.view(activity, icon, color, 20), new LinearLayout.LayoutParams(Sheet.px(activity, 20), Sheet.px(activity, 20)));
        TextView words = Sheet.text(activity, name, 12, color, main ? Sheet.BOLD : Sheet.BODY);
        words.setPadding(0, Sheet.px(activity, 4), 0, 0);
        words.setGravity(Gravity.CENTER_HORIZONTAL);
        b.addView(words);
        b.setContentDescription(name);
        b.setOnClickListener(v -> { if (!busy) click.onClick(v); });
        return b;
    }

    // ── Drawing ────────────────────────────────────────────────────────────

    private void draw() {
        deck.removeAllViews();
        int n = Math.min(SHOWN, saves.size());
        for (int z = n - 1; z >= 0; z--) {
            View card = card(saves.get(z), z == 0);
            pose(card, z);
            deck.addView(card, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        if (n > 0) wire(deck.getChildAt(deck.getChildCount() - 1));
    }

    /** z = 0 on top; behind it each card sits a little higher and smaller, tilted. */
    private void pose(View card, float z) {
        // Scaling shrinks towards the middle, so lift each card by that too: its top edge shows above the one in front.
        card.setTranslationY(-z * (Sheet.px(activity, 12) + cardHeight * 0.03f));
        card.setScaleX(1 - z * 0.06f);
        card.setScaleY(1 - z * 0.06f);
        card.setRotation(z <= 0 ? 0 : z > 1 ? 1.4f : -1.2f * z);
        card.setTranslationX(0);
        card.setAlpha(1);
    }

    private View card(JSONObject note, boolean top) {
        FrameLayout card = new FrameLayout(activity);
        card.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(activity, 22), Sheet.px(activity, 1), Sheet.LINE));
        card.setClipToOutline(true);
        card.setElevation(Sheet.px(activity, top ? 6 : 2));
        ImageView cover = new ImageView(activity);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        String url = Labels.cover(note);
        if (url != null) Images.load(cover, url, activity.getResources().getDisplayMetrics().widthPixels);
        card.addView(cover, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        View shade = new View(activity);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x000E0E0C, 0xE60E0E0C}));
        card.addView(shade, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Sheet.px(activity, 200), Gravity.BOTTOM));

        LinearLayout words = Sheet.column(activity, 4);
        words.setPadding(Sheet.px(activity, 18), 0, Sheet.px(activity, 18), Sheet.px(activity, 18));
        TextView title = Sheet.text(activity, Labels.title(note), 26, Sheet.TEXT, Sheet.HEAD);
        title.setMaxLines(3);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setLineSpacing(0, 0.95f);
        words.addView(title);
        boolean fresh = "new".equals(note.optString("user_state", "new"));
        int open = Labels.openActions(note);
        String sub = (fresh ? "Never opened. " : "") + (open > 0 ? open + (open == 1 ? " to-do" : " to-dos") : "Nothing to do in it");
        words.addView(Sheet.text(activity, sub, 13, fresh ? Sheet.SIGNAL : Sheet.MUTED, Sheet.BODY));
        card.addView(words, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        if (top) {
            card.addView(stamp("check", "Done", Sheet.SIGNAL), stampAt(Gravity.TOP | Gravity.START));
            card.addView(stamp("x", "Not now", Sheet.TEXT), stampAt(Gravity.TOP | Gravity.END));
            card.addView(stamp("bell", "Remind me", Sheet.TEXT), stampAt(Gravity.CENTER));
            card.setContentDescription(Labels.title(note) + ". " + sub + ". Swipe right: done. Left: not now. Up: remind me.");
            card.setFocusable(true);
        } else {
            card.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }
        return card;
    }

    private FrameLayout.LayoutParams stampAt(int gravity) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, gravity);
        int m = Sheet.px(activity, 18);
        p.setMargins(m, m, m, m);
        return p;
    }

    private View stamp(String icon, String words, int color) {
        LinearLayout s = new LinearLayout(activity);
        s.setGravity(Gravity.CENTER_VERTICAL);
        s.setPadding(Sheet.px(activity, 10), Sheet.px(activity, 6), Sheet.px(activity, 12), Sheet.px(activity, 6));
        s.setBackground(Sheet.shape(0xCC0E0E0C, Sheet.px(activity, 10), Sheet.px(activity, 2), color));
        s.addView(Icons.view(activity, icon, color, 18), new LinearLayout.LayoutParams(Sheet.px(activity, 18), Sheet.px(activity, 18)));
        TextView t = Sheet.text(activity, words, 16, color, Sheet.HEAD);
        t.setPadding(Sheet.px(activity, 6), 0, 0, 0);
        s.addView(t);
        s.setAlpha(0f);
        s.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return s;
    }

    // ── Moving ─────────────────────────────────────────────────────────────

    @SuppressLint("ClickableViewAccessibility")
    private void wire(View card) {
        FrameLayout c = (FrameLayout) card;
        View done = c.getChildAt(c.getChildCount() - 3), later = c.getChildAt(c.getChildCount() - 2), remind = c.getChildAt(c.getChildCount() - 1);
        float[] start = new float[2];
        boolean[] moving = {false};
        float far = Sheet.px(activity, 90);
        card.setOnTouchListener((v, e) -> {
            if (busy) return true;
            float dx = e.getRawX() - start[0], dy = e.getRawY() - start[1];
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    start[0] = e.getRawX();
                    start[1] = e.getRawY();
                    moving[0] = false;
                    v.animate().cancel();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!moving[0] && Math.hypot(dx, dy) > Sheet.px(activity, 8)) {
                        moving[0] = true;
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    if (!moving[0]) return true;
                    boolean up = -dy > Math.abs(dx);
                    float p = (float) Math.min(1, Math.hypot(dx, dy) / Sheet.px(activity, 120));
                    v.setTranslationX(dx);
                    v.setTranslationY(dy);
                    v.setRotation(dx / Sheet.px(activity, 18));
                    done.setAlpha(up ? 0 : Math.max(0, dx / far));
                    later.setAlpha(up ? 0 : Math.max(0, -dx / far));
                    remind.setAlpha(up ? Math.max(0, -dy / far) : 0);
                    for (int i = 0; i < deck.getChildCount() - 1; i++) {
                        int z = deck.getChildCount() - 1 - i;
                        pose(deck.getChildAt(i), z - p);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (!moving[0]) {
                        if (e.getActionMasked() == MotionEvent.ACTION_UP) NoteActivity.open(activity, saves.get(0).optString("id"));
                        return true;
                    }
                    boolean isUp = -dy > Math.abs(dx);
                    if (e.getActionMasked() == MotionEvent.ACTION_UP && isUp && -dy > far) fling(0, -1);
                    else if (e.getActionMasked() == MotionEvent.ACTION_UP && !isUp && Math.abs(dx) > far) fling(dx > 0 ? 1 : -1, 0);
                    else {
                        v.animate().translationX(0).translationY(0).rotation(0).setDuration(320)
                                .setInterpolator(new android.view.animation.OvershootInterpolator(1.4f)).start();
                        done.setAlpha(0);
                        later.setAlpha(0);
                        remind.setAlpha(0);
                        for (int i = 0; i < deck.getChildCount() - 1; i++) {
                            View b = deck.getChildAt(i);
                            int z = deck.getChildCount() - 1 - i;
                            b.animate().translationY(-z * (Sheet.px(activity, 12) + cardHeight * 0.03f)).scaleX(1 - z * 0.06f).scaleY(1 - z * 0.06f)
                                    .rotation(z > 1 ? 1.4f : -1.2f * z).setDuration(200).start();
                        }
                    }
                    return true;
            }
            return true;
        });
        card.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK);
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.card_done, "Done"));
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.card_later, "Not now"));
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.card_remind, "Remind me"));
            }

            @Override public boolean performAccessibilityAction(View host, int action, android.os.Bundle args) {
                if (action == AccessibilityNodeInfo.ACTION_CLICK) { NoteActivity.open(activity, saves.get(0).optString("id")); return true; }
                if (action == R.id.card_done) { fling(1, 0); return true; }
                if (action == R.id.card_later) { fling(-1, 0); return true; }
                if (action == R.id.card_remind) { fling(0, -1); return true; }
                return super.performAccessibilityAction(host, action, args);
            }
        });
    }

    /** x = 1 right (done), -1 left (not now); y = -1 up (remind me). */
    private void fling(int x, int y) {
        if (busy || saves.isEmpty()) return;
        busy = true;
        View top = deck.getChildAt(deck.getChildCount() - 1);
        JSONObject note = saves.get(0);
        String id = note.optString("id");
        String was = note.optString("user_state", "new");
        List<String> before = new ArrayList<>(ORDER);
        Rows.buzz(top);
        int w = activity.getResources().getDisplayMetrics().widthPixels;
        top.animate().translationX(x * w * 1.2f).translationY(y != 0 ? -w * 1.4f : Sheet.px(activity, 40))
                .rotation(x * 24).setDuration(240).withEndAction(() -> {
                    busy = false;
                    ORDER.remove(id);
                    ORDER.add(id);
                    if (x > 0) {
                        Vault.get(activity).setState(id, "done");
                        Snack.show(activity, "Marked done", () -> {
                            Vault.get(activity).setState(id, was);
                            ORDER.clear();
                            ORDER.addAll(before);
                            changed.run();
                        });
                    } else if (x < 0) {
                        Snack.show(activity, "Back of the pile", () -> {
                            ORDER.clear();
                            ORDER.addAll(before);
                            changed.run();
                        });
                    } else {
                        ReminderViews.pick(activity, id, changed);
                    }
                    changed.run();
                }).start();
    }

    private void shuffle() {
        Collections.shuffle(ORDER);
        Rows.buzz(deck);
        changed.run();
    }
}
