package dev.reelsharing.share;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** The Saves tab: covers in a grid (2, 3 or 4 across) or a list; hold a cover to peek and flip its frames. */
final class SavesGrid {
    interface Host {
        /** Selecting: tap adds or takes away. Null when not selecting. */
        Set<String> selected();
        void startSelecting(String firstId);
        void selectionChanged();
        void changed();
    }

    private SavesGrid() {}

    /** The tools under the search: All / New / Done, sort, cover size, grid or list, select. */
    /** A filter was picked (java.util.function needs API 24). */
    interface Pick {
        void accept(String filter);
    }

    static View tools(Activity activity, String filter, Runnable redraw, Pick pickFilter, Host host) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        for (String[] f : new String[][]{{"all", "All"}, {"new", "New"}, {"done", "Done"}}) {
            boolean on = f[0].equals(filter);
            TextView pill = Sheet.text(activity, f[1], 14, on ? Sheet.BG : Sheet.MUTED, on ? Sheet.BOLD : Sheet.BODY);
            pill.setPadding(Sheet.px(activity, 13), Sheet.px(activity, 8), Sheet.px(activity, 13), Sheet.px(activity, 8));
            pill.setBackground(Sheet.shape(on ? Sheet.TEXT : 0, Sheet.px(activity, 99), Sheet.px(activity, 1), on ? Sheet.TEXT : Sheet.LINE));
            pill.setSelected(on);
            pill.setOnClickListener(v -> pickFilter.accept(f[0]));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            p.rightMargin = Sheet.px(activity, 6);
            row.addView(pill, p);
        }
        row.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1));
        boolean oldest = Look.oldestFirst(activity);
        row.addView(Icons.button(activity, "arrow-down-wide-narrow", oldest ? "Oldest first. Show newest first" : "Newest first. Show oldest first", v -> {
            Look.setOldestFirst(activity, !oldest);
            Toast.makeText(activity, oldest ? "Newest first" : "Oldest first", Toast.LENGTH_SHORT).show();
            redraw.run();
        }));
        int columns = Look.columns(activity);
        if (columns != 0) {
            row.addView(Icons.button(activity, columns == 2 ? "grid-3x3" : "grid-2x2",
                    "Covers " + columns + " across. Change the size", v -> {
                        Look.setColumns(activity, columns == 2 ? 3 : columns == 3 ? 4 : 2);
                        redraw.run();
                    }));
        }
        row.addView(Icons.button(activity, columns == 0 ? "layout-grid" : "rows-3", columns == 0 ? "Show covers" : "Show a list", v -> {
            Look.setColumns(activity, columns == 0 ? 3 : 0);
            redraw.run();
        }));
        row.addView(Icons.button(activity, "circle-check", "Select saves", v -> host.startSelecting(null)));
        return row;
    }

    /** Fills {@code box} with the saves that pass; says why it's empty when none do. */
    /** Saves the grid has already shown: a redraw springs in only the ones that just landed. */
    private static final Motion.Arrivals ARRIVALS = new Motion.Arrivals();
    /** The cover just picked or unpicked: it springs to its new size on the redraw instead of jumping. */
    private static String justPicked;

    static void fill(Activity activity, LinearLayout box, JSONArray source, String filter, String query, Map<String, String> names, Host host) {
        box.removeAllViews();
        List<String> landed = new java.util.ArrayList<>();
        for (int i = 0; source != null && i < source.length(); i++) {
            JSONObject note = source.optJSONObject(i);
            if (note != null && ARRIVALS.isNew(arrivalKey(note))) landed.add(note.optString("id"));
        }
        ARRIVALS.drawn();
        try {
            fillNow(activity, box, source, filter, query, names, host, landed);
        } finally {
            justPicked = null;
        }
    }

    /** By the video, not the id: a share's phone-only row and the server's row that replaces it are one arrival. */
    private static String arrivalKey(JSONObject note) {
        String url = note.optString("original_url");
        String key = url.isEmpty() ? null : ShareLinks.key(url);
        return key != null ? key : note.optString("id");
    }

    private static void fillNow(Activity activity, LinearLayout box, JSONArray source, String filter, String query,
                                Map<String, String> names, Host host, List<String> landed) {
        List<JSONObject> shown = new java.util.ArrayList<>();
        for (int i = 0; source != null && i < source.length(); i++) {
            JSONObject note = source.optJSONObject(i);
            if (note != null && (!query.isEmpty() || Labels.matches(note, filter))) shown.add(note);
        }
        if (Look.oldestFirst(activity)) java.util.Collections.reverse(shown);
        if (shown.isEmpty()) {
            String empty = !query.isEmpty() ? "No saves match that. Try fewer words."
                    : "done".equals(filter) ? "Nothing done yet. Swipe a card right on Home."
                    : "new".equals(filter) ? "Nothing new. Share a reel to ReelSharing."
                    : "Nothing saved yet. In Instagram, YouTube or Reddit tap Share, then ReelSharing.";
            box.addView(Sheet.text(activity, empty, 15, Sheet.MUTED, Sheet.BODY), Sheet.wide(activity, 18));
            return;
        }
        int columns = Look.columns(activity);
        if (columns == 0) {
            LinearLayout list = Sheet.column(activity, 10);
            for (JSONObject note : shown) {
                View row = SaveRows.row(activity, note, names, host::changed);
                list.addView(row);
                int at = landed.indexOf(note.optString("id"));
                if (at >= 0) Motion.arrive(row, at);
            }
            box.addView(list, Sheet.wide(activity, 14));
            return;
        }
        int gap = Sheet.px(activity, 5);
        LinearLayout grid = Sheet.column(activity, 5);
        LinearLayout row = null;
        for (int i = 0; i < shown.size(); i++) {
            if (i % columns == 0) {
                row = new LinearLayout(activity);
                grid.addView(row);
            }
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (i % columns > 0) p.leftMargin = gap;
            View cell = cell(activity, shown.get(i), columns, host);
            row.addView(cell, p);
            int at = landed.indexOf(shown.get(i).optString("id"));
            if (at >= 0) Motion.arrive(cell, at);
        }
        for (int i = shown.size() % columns; i > 0 && i < columns; i++) {   // keep the last row's covers the same size
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, 1, 1);
            p.leftMargin = gap;
            row.addView(new View(activity), p);
        }
        box.addView(grid, Sheet.wide(activity, 0));
        TextView hint = Sheet.text(activity, host.selected() == null ? "Hold a cover to peek" : "Tap covers to pick them", 13, Sheet.MUTED, Sheet.BODY);
        hint.setGravity(Gravity.CENTER);
        box.addView(hint, Sheet.wide(activity, 16));
    }

    @SuppressLint("ClickableViewAccessibility")
    private static View cell(Activity activity, JSONObject note, int columns, Host host) {
        String id = note.optString("id");
        LinearLayout box = Sheet.column(activity, 0);
        // A 3:4 cover with corners of 7, as in the mockup's contact sheet.
        FrameLayout frame = new FrameLayout(activity) {
            @Override protected void onMeasure(int w, int h) {
                int width = MeasureSpec.getSize(w);
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(width * 4 / 3, MeasureSpec.EXACTLY));
            }
        };
        int corner = Sheet.px(activity, 7);
        frame.setBackground(Sheet.shape(Sheet.RAISED, corner, 0, 0));
        frame.setClipToOutline(true);
        Set<String> picked = host.selected();
        boolean on = picked != null && picked.contains(id);
        ImageView cover = new ImageView(activity);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        String url = Labels.cover(note);
        if (url != null) Images.load(cover, url, activity.getResources().getDisplayMetrics().widthPixels / columns);
        if (id.equals(justPicked)) {   // just tapped: spring from the old size to the new one
            float from = on ? 1f : 0.9f;
            float to = on ? 0.9f : 1f;
            cover.setScaleX(from);
            cover.setScaleY(from);
            cover.animate().scaleX(to).scaleY(to).setDuration(300).setInterpolator(Motion.SPRING).start();
        }
        if (on) {   // picked: the cover shrinks inside an orange edge
            if (!id.equals(justPicked)) {
                cover.setScaleX(0.9f);
                cover.setScaleY(0.9f);
            }
            cover.setBackground(Sheet.shape(Sheet.RAISED, corner, 0, 0));
            cover.setClipToOutline(true);
        }
        frame.addView(cover, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        String state = note.optString("user_state", "new");
        boolean done = "done".equals(state);
        if (done) cover.setAlpha(0.4f);
        if (columns == 2) {   // two across: the title over the bottom of the cover
            TextView title = Sheet.text(activity, Labels.title(note), 18, Sheet.TEXT, Sheet.HEAD_SEMI);
            title.setMaxLines(3);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setLineSpacing(0, 0.95f);
            title.setPadding(Sheet.px(activity, 9), Sheet.px(activity, 26), Sheet.px(activity, 9), Sheet.px(activity, 8));
            title.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x000E0E0C, 0xF00E0E0C}));
            frame.addView(title, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        }
        if (Labels.inProgress(note.optString("status"))) {
            TextView busy = Sheet.text(activity, "Reading…", 11, Sheet.TEXT, Sheet.BODY);
            busy.setGravity(Gravity.CENTER);
            frame.addView(busy, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else if ("new".equals(state)) {
            // A 10 dp orange dot, top left, inside a soft dark ring so it reads on any cover.
            View dot = new View(activity);
            GradientDrawable ring = new GradientDrawable();
            ring.setShape(GradientDrawable.OVAL);
            ring.setColor(0x990E0E0C);
            GradientDrawable d = new GradientDrawable();
            d.setShape(GradientDrawable.OVAL);
            d.setColor(Sheet.SIGNAL);
            LayerDrawable both = new LayerDrawable(new Drawable[]{ring, d});
            int three = Sheet.px(activity, 3);
            both.setLayerInset(1, three, three, three, three);
            dot.setBackground(both);
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(Sheet.px(activity, 16), Sheet.px(activity, 16), Gravity.TOP | Gravity.START);
            p.setMargins(Sheet.px(activity, 5), Sheet.px(activity, 5), 0, 0);
            frame.addView(dot, p);
        } else if (done) {
            FrameLayout badge = new FrameLayout(activity);
            badge.setBackground(Sheet.shape(Sheet.TEXT, Sheet.px(activity, 9), 0, 0));
            badge.addView(Icons.view(activity, "check", Sheet.BG, 13));
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(Sheet.px(activity, 19), Sheet.px(activity, 19), Gravity.TOP | Gravity.END);
            p.setMargins(0, Sheet.px(activity, 7), Sheet.px(activity, 7), 0);
            frame.addView(badge, p);
        }
        if (on) {
            View ring = new View(activity);
            ring.setBackground(Sheet.shape(0, corner, Sheet.px(activity, 3), Sheet.SIGNAL));
            frame.addView(ring, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        box.addView(frame);
        String said = Labels.title(note) + ("new".equals(state) ? ". Never opened" : done ? ". Done" : "");
        frame.setContentDescription(picked == null ? said : said + (picked.contains(id) ? ". Picked" : ". Not picked"));
        frame.setForeground(Sheet.ripple(activity, corner));
        Motion.press(frame, 0.96f);
        frame.setOnClickListener(v -> {
            if (host.selected() != null) {
                if (!host.selected().remove(id)) host.selected().add(id);
                justPicked = id;
                Rows.buzz(v);
                host.selectionChanged();
            } else if (Vault.get(activity).note(id) == null) {
                host.changed();
            } else {
                NoteActivity.open(activity, id);
            }
        });
        frame.setOnLongClickListener(v -> {
            Rows.buzz(v);
            if (host.selected() != null) host.startSelecting(id);
            else peek(activity, note, host);
            return true;
        });
        return box;
    }

    /** A big cover that flips through the save's frames, its title and summary, four quick actions and Open. */
    static void peek(Activity activity, JSONObject note, Host host) {
        String id = note.optString("id");
        List<String> frames = Labels.frames(note);
        if (frames.isEmpty() && Labels.cover(note) != null) frames = java.util.Collections.singletonList(Labels.cover(note));
        List<String> pics = frames;
        Dialog[] dialog = new Dialog[1];
        LinearLayout content = Sheet.column(activity, 0);
        FrameLayout stage = new FrameLayout(activity);
        stage.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(activity, 15), 0, 0));
        stage.setClipToOutline(true);
        ImageView picture = new ImageView(activity);
        picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
        stage.addView(picture, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout ticks = new LinearLayout(activity);
        ticks.setPadding(Sheet.px(activity, 10), Sheet.px(activity, 10), Sheet.px(activity, 10), 0);
        for (int i = 0; pics.size() > 1 && i < pics.size(); i++) {
            View t = new View(activity);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, Sheet.px(activity, 3), 1);
            if (i > 0) p.leftMargin = Sheet.px(activity, 4);
            ticks.addView(t, p);
        }
        stage.addView(ticks, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));
        int height = Math.min(Sheet.px(activity, 320), Math.round(activity.getResources().getDisplayMetrics().heightPixels * 0.42f));
        content.addView(stage, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height));
        stage.setContentDescription(pics.size() > 1 ? pics.size() + " frames, flipping" : "Cover");

        Handler main = new Handler(Looper.getMainLooper());
        int[] at = {0};
        int width = activity.getResources().getDisplayMetrics().widthPixels;
        Runnable[] flip = new Runnable[1];
        flip[0] = () -> {
            if (pics.isEmpty()) return;
            show(activity, picture, ticks, pics, at[0], width);
            at[0] = (at[0] + 1) % pics.size();
            if (pics.size() > 1) main.postDelayed(flip[0], 700);
        };
        flip[0].run();
        // A finger on the picture scrubs through the frames.
        stage.setOnTouchListener((v, e) -> {
            if (pics.size() < 2) return false;
            main.removeCallbacks(flip[0]);
            int i = Math.max(0, Math.min(pics.size() - 1, (int) (e.getX() / Math.max(1, v.getWidth()) * pics.size())));
            at[0] = i;
            show(activity, picture, ticks, pics, i, width);
            if (e.getActionMasked() == MotionEvent.ACTION_UP || e.getActionMasked() == MotionEvent.ACTION_CANCEL) main.postDelayed(flip[0], 1200);
            return true;
        });

        TextView title = Sheet.text(activity, Labels.title(note), 27, Sheet.TEXT, Sheet.HEAD);
        title.setLineSpacing(0, 0.98f);
        title.setMaxLines(3);
        title.setEllipsize(TextUtils.TruncateAt.END);
        content.addView(title, Sheet.wide(activity, 12));
        String summary = note.optString("summary", "");
        if (!summary.isEmpty() && !"null".equals(summary)) {
            TextView words = Sheet.text(activity, summary, 14.5f, 0xFFC9C5BB, Sheet.BODY);
            words.setMaxLines(4);
            words.setEllipsize(TextUtils.TruncateAt.END);
            content.addView(words, Sheet.wide(activity, 6));
        }

        boolean done = "done".equals(note.optString("user_state"));
        LinearLayout quick = new LinearLayout(activity);
        quick.addView(tile(activity, "check", done ? "Not done" : "Done", v -> {
            Dialogs.dismiss(dialog[0]);
            Vault.get(activity).setState(id, done ? "opened" : "done");
            host.changed();
            if (!done) Snack.show(activity, "Done", () -> { Vault.get(activity).setState(id, "opened"); host.changed(); });
        }), quickAt(activity, false));
        quick.addView(tile(activity, "bell", "Remind me", v -> {
            Dialogs.dismiss(dialog[0]);
            ReminderViews.pick(activity, id, host::changed);
        }), quickAt(activity, true));
        quick.addView(tile(activity, "folder-plus", "Collect", v -> {
            Dialogs.dismiss(dialog[0]);
            CollectionViews.pick(activity, id, host::changed);
        }), quickAt(activity, true));
        quick.addView(tile(activity, "trash-2", "Delete", v -> {
            Dialogs.dismiss(dialog[0]);
            Dialogs.show(activity, new Sheet(activity).title("Delete this save?")
                    .message("It goes from your vault and your memory: its to-dos, reminders and collections too.")
                    .primary("Delete", () -> { Vault.get(activity).delete(id); host.changed(); })
                    .secondary("Cancel", () -> { })
                    .create());
        }), quickAt(activity, true));
        content.addView(quick, Sheet.wide(activity, 17));
        TextView open = Sheet.button(activity, "Open", true, v -> {
            Dialogs.dismiss(dialog[0]);
            NoteActivity.open(activity, id);
        });
        open.setBackground(Sheet.shape(Sheet.SIGNAL, Sheet.px(activity, 13), 0, 0));
        open.setForeground(Sheet.ripple(activity, Sheet.px(activity, 13)));
        content.addView(open, Sheet.wide(activity, 10));

        android.widget.ScrollView scroll = new android.widget.ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(content);
        dialog[0] = new Sheet(activity).view(scroll).create();
        dialog[0].setOnDismissListener(d -> main.removeCallbacks(flip[0]));
        Dialogs.show(activity, dialog[0]);
    }

    private static void show(Activity activity, ImageView picture, LinearLayout ticks, List<String> pics, int at, int width) {
        Images.load(picture, pics.get(at), width);
        for (int k = 0; k < ticks.getChildCount(); k++) {
            ticks.getChildAt(k).setBackground(Sheet.shape(k == at ? Sheet.TEXT : 0x66F2EFE8, Sheet.px(activity, 9), 0, 0));
        }
    }

    private static LinearLayout.LayoutParams quickAt(Activity activity, boolean gap) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        if (gap) p.leftMargin = Sheet.px(activity, 8);
        return p;
    }

    /** One of the peek's four squares: an icon over a word. */
    private static View tile(Activity activity, String icon, String word, View.OnClickListener click) {
        LinearLayout t = new LinearLayout(activity);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        t.setPadding(Sheet.px(activity, 2), Sheet.px(activity, 12), Sheet.px(activity, 2), Sheet.px(activity, 12));
        t.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(activity, 13), 0, 0));
        t.setForeground(Sheet.ripple(activity, Sheet.px(activity, 13)));
        t.addView(Icons.view(activity, icon, Sheet.TEXT, 22), new LinearLayout.LayoutParams(Sheet.px(activity, 22), Sheet.px(activity, 22)));
        TextView w = Sheet.text(activity, word, 12.5f, Sheet.TEXT, Sheet.BODY);
        w.setSingleLine(true);
        w.setGravity(Gravity.CENTER_HORIZONTAL);
        w.setPadding(0, Sheet.px(activity, 7), 0, 0);
        t.addView(w);
        t.setContentDescription(word);
        t.setOnClickListener(click);
        return t;
    }
}
