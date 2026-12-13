package dev.reelsharing.share;

import android.animation.TimeInterpolator;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Home's collections: each one a little fan of three covers from its saves, tipped apart,
 * with its name and how many saves it holds. Pressing one spreads the fan. The last fan is
 * a dashed "Organise", which sorts saves from a sentence.
 */
final class Fans {
    /** The mockup's spring: a little past, then back. */
    private static final TimeInterpolator SPRING = new PathInterpolator(0.2f, 0.9f, 0.3f, 1.3f);

    private Fans() {}

    static View of(Activity activity, JSONArray collections, Runnable afterCommand) {
        Vault vault = Vault.get(activity);
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setClipChildren(false);   // tipped covers reach a little past their fan
        row.setClipToPadding(false);
        int side = Sheet.px(activity, 20);
        row.setPadding(side, Sheet.px(activity, 4), side, Sheet.px(activity, 6));
        for (int i = 0; collections != null && i < collections.length(); i++) {
            JSONObject c = collections.optJSONObject(i);
            if (c == null) continue;
            int count = c.optInt("count");
            String id = c.optString("id");
            if (count <= 0 || id.isEmpty()) continue;   // empty ones wait in the menu's list
            String name = CollectionViews.field(c, "name");
            String label = CollectionViews.label(c);
            add(row, fan(activity, covers(vault.notesIn(id)), label, count == 1 ? "1 save" : count + " saves",
                    v -> CollectionActivity.open(activity, id, name)));
        }
        add(row, fan(activity, null, "Organise", "In your own words", v -> CollectionViews.command(activity, afterCommand)));
        HorizontalScrollView scroll = new HorizontalScrollView(activity);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        scroll.setClipChildren(false);
        scroll.addView(row);
        return scroll;
    }

    /** Lays the strip from edge to edge of the screen, past the page's own margin. */
    static LinearLayout.LayoutParams bleed(Activity activity, int topDp) {
        LinearLayout.LayoutParams params = Sheet.wide(activity, topDp);
        params.leftMargin = -Sheet.px(activity, 20);
        params.rightMargin = -Sheet.px(activity, 20);
        return params;
    }

    private static void add(LinearLayout row, View fan) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(Sheet.px(row.getContext(), 118),
                ViewGroup.LayoutParams.WRAP_CONTENT);
        if (row.getChildCount() > 0) params.leftMargin = Sheet.px(row.getContext(), 22);
        row.addView(fan, params);
    }

    /** Up to three pictures: the first covers of its saves, or more frames of the one save it has. */
    static List<String> covers(JSONArray notes) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < notes.length() && out.size() < 3; i++) {
            JSONObject note = notes.optJSONObject(i);
            String url = note == null ? null : Labels.cover(note);
            if (url != null && !out.contains(url)) out.add(url);
        }
        for (int i = 0; i < notes.length() && out.size() < 3; i++) {
            JSONObject note = notes.optJSONObject(i);
            if (note == null) continue;
            for (String url : Labels.frames(note)) {
                if (out.size() >= 3) break;
                if (!out.contains(url)) out.add(url);
            }
        }
        return out;
    }

    /** One fan. {@code covers} null draws the dashed Organise card. */
    @SuppressLint("ClickableViewAccessibility")
    private static View fan(Activity activity, List<String> covers, String title, String sub, View.OnClickListener click) {
        LinearLayout fan = new LinearLayout(activity);
        fan.setOrientation(LinearLayout.VERTICAL);
        fan.setClipChildren(false);
        FrameLayout pile = new FrameLayout(activity);
        pile.setClipChildren(false);
        int w = Sheet.px(activity, 84), h = Sheet.px(activity, 118);
        View back = null, front = null;
        if (covers == null) {
            FrameLayout dashed = new FrameLayout(activity);
            GradientDrawable line = new GradientDrawable();
            line.setCornerRadius(Sheet.px(activity, 9));
            line.setStroke(Sheet.px(activity, 1.5f), 0xFF5A564C, Sheet.px(activity, 5), Sheet.px(activity, 4));
            dashed.setBackground(line);
            dashed.addView(Icons.view(activity, "sparkles", Sheet.SIGNAL, 22));
            pile.addView(dashed, at(activity, w, h));
        } else {
            // Back two first (tipped left and right), the main cover last so it sits on top.
            back = card(activity, covers.size() > 1 ? covers.get(1) : null);
            front = card(activity, covers.size() > 2 ? covers.get(2) : null);
            View main = card(activity, covers.isEmpty() ? null : covers.get(0));
            pile.addView(back, at(activity, w, h));
            pile.addView(front, at(activity, w, h));
            pile.addView(main, at(activity, w, h));
            fold(back, front, activity, false, false);
        }
        fan.addView(pile, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Sheet.px(activity, 132)));

        TextView name = Sheet.text(activity, title, 14, Sheet.TEXT, Sheet.BOLD);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams nameParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        nameParams.topMargin = Sheet.px(activity, 9);
        fan.addView(name, nameParams);
        TextView small = Sheet.text(activity, sub, 13, Sheet.MUTED, Sheet.BODY);
        small.setSingleLine(true);
        small.setEllipsize(TextUtils.TruncateAt.END);
        fan.addView(small);

        fan.setContentDescription(title + ", " + sub);
        fan.setClickable(true);
        fan.setOnClickListener(click);
        if (back != null) {
            View b = back, f = front;
            fan.setOnTouchListener((v, e) -> {
                int action = e.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) fold(b, f, activity, true, true);
                else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) fold(b, f, activity, false, true);
                return false;   // the click still happens
            });
        }
        return fan;
    }

    /** Tip the back covers out: a little at rest, wider while pressed. */
    private static void fold(View back, View front, Activity activity, boolean spread, boolean animate) {
        float shift = Sheet.px(activity, spread ? 24 : 15);
        float left = spread ? -20 : -12, right = spread ? 19 : 11;
        if (!animate) {
            back.setTranslationX(-shift);
            back.setRotation(left);
            front.setTranslationX(shift);
            front.setRotation(right);
            return;
        }
        back.animate().translationX(-shift).rotation(left).setDuration(250).setInterpolator(SPRING).start();
        front.animate().translationX(shift).rotation(right).setDuration(250).setInterpolator(SPRING).start();
    }

    private static FrameLayout.LayoutParams at(Activity activity, int w, int h) {
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(w, h);
        params.leftMargin = Sheet.px(activity, 15);
        params.topMargin = Sheet.px(activity, 8);
        return params;
    }

    /** A cover with rounded corners and a thin dark edge, so tipped covers stay apart. */
    private static View card(Activity activity, String url) {
        FrameLayout edge = new FrameLayout(activity);
        edge.setBackground(Sheet.shape(Sheet.BG, Sheet.px(activity, 9), 0, 0));
        edge.setClipToOutline(true);
        int two = Sheet.px(activity, 2);
        edge.setPadding(two, two, two, two);
        ImageView image = new ImageView(activity);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(activity, 7), 0, 0));
        image.setClipToOutline(true);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (url != null) Images.load(image, url, Sheet.px(activity, 84));
        edge.addView(image, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        edge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return edge;
    }
}
