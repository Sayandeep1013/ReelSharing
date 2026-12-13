package dev.reelsharing.share;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.graphics.drawable.GradientDrawable;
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
            TextView pill = Sheet.text(activity, f[1], 13, on ? Sheet.BG : Sheet.MUTED, on ? Sheet.BOLD : Sheet.BODY);
            pill.setPadding(Sheet.px(activity, 14), Sheet.px(activity, 8), Sheet.px(activity, 14), Sheet.px(activity, 8));
            pill.setBackground(Sheet.shape(on ? Sheet.TEXT : 0, Sheet.px(activity, 18), on ? 0 : Sheet.px(activity, 1), Sheet.LINE));
            pill.setSelected(on);
            pill.setOnClickListener(v -> pickFilter.accept(f[0]));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            p.rightMargin = Sheet.px(activity, 6);
            row.addView(pill, p);
        }
        row.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1));
        boolean oldest = Look.oldestFirst(activity);
        row.addView(Icons.button(activity, oldest ? "arrow-up" : "arrow-down-wide-narrow", oldest ? "Oldest first. Show newest first" : "Newest first. Show oldest first", v -> {
            Look.setOldestFirst(activity, !oldest);
            Toast.makeText(activity, oldest ? "Newest first" : "Oldest first", Toast.LENGTH_SHORT).show();
            redraw.run();
        }));
        int columns = Look.columns(activity);
        if (columns != 0) {
            row.addView(Icons.button(activity, columns == 2 ? "grid-3x3" : columns == 3 ? "layout-grid" : "grid-2x2",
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
    static void fill(Activity activity, LinearLayout box, JSONArray source, String filter, String query, Map<String, String> names, Host host) {
        box.removeAllViews();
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
            for (JSONObject note : shown) list.addView(SaveRows.row(activity, note, names, host::changed));
            box.addView(list, Sheet.wide(activity, 14));
            return;
        }
        int gap = Sheet.px(activity, 6);
        LinearLayout grid = Sheet.column(activity, 6);
        LinearLayout row = null;
        for (int i = 0; i < shown.size(); i++) {
            if (i % columns == 0) {
                row = new LinearLayout(activity);
                grid.addView(row);
            }
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (i % columns > 0) p.leftMargin = gap;
            row.addView(cell(activity, shown.get(i), columns, host), p);
        }
        for (int i = shown.size() % columns; i > 0 && i < columns; i++) {   // keep the last row's covers the same size
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, 1, 1);
            p.leftMargin = gap;
            row.addView(new View(activity), p);
        }
        box.addView(grid, Sheet.wide(activity, 14));
        TextView hint = Sheet.text(activity, host.selected() == null ? "Hold a cover to peek" : "Tap covers to pick them", 12, Sheet.MUTED, Sheet.BODY);
        hint.setGravity(Gravity.CENTER);
        box.addView(hint, Sheet.wide(activity, 14));
    }

    @SuppressLint("ClickableViewAccessibility")
    private static View cell(Activity activity, JSONObject note, int columns, Host host) {
        String id = note.optString("id");
        LinearLayout box = Sheet.column(activity, 6);
        FrameLayout frame = new FrameLayout(activity) {
            @Override protected void onMeasure(int w, int h) {
                int width = MeasureSpec.getSize(w);
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(width * 16 / 9, MeasureSpec.EXACTLY));
            }
        };
        frame.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(activity, columns == 4 ? 8 : 12), 0, 0));
        frame.setClipToOutline(true);
        ImageView cover = new ImageView(activity);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        String url = Labels.cover(note);
        if (url != null) Images.load(cover, url, activity.getResources().getDisplayMetrics().widthPixels / columns);
        frame.addView(cover, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        String state = note.optString("user_state", "new");
        boolean done = "done".equals(state);
        if (done) cover.setAlpha(0.45f);
        if (Labels.inProgress(note.optString("status"))) {
            TextView busy = Sheet.text(activity, "Reading…", 11, Sheet.TEXT, Sheet.BODY);
            busy.setGravity(Gravity.CENTER);
            frame.addView(busy, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else if ("new".equals(state)) {
            View dot = new View(activity);
            dot.setBackground(Sheet.shape(Sheet.SIGNAL, Sheet.px(activity, 5), Sheet.px(activity, 2), Sheet.BG));
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(Sheet.px(activity, 12), Sheet.px(activity, 12), Gravity.TOP | Gravity.END);
            p.setMargins(0, Sheet.px(activity, 6), Sheet.px(activity, 6), 0);
            frame.addView(dot, p);
        } else if (done) {
            FrameLayout badge = new FrameLayout(activity);
            badge.setBackground(Sheet.shape(Sheet.TEXT, Sheet.px(activity, 11), 0, 0));
            badge.addView(Icons.view(activity, "check", Sheet.BG, 14));
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(Sheet.px(activity, 22), Sheet.px(activity, 22), Gravity.TOP | Gravity.END);
            p.setMargins(0, Sheet.px(activity, 6), Sheet.px(activity, 6), 0);
            frame.addView(badge, p);
        }
        Set<String> picked = host.selected();
        if (picked != null) {
            boolean on = picked.contains(id);
            View ring = new View(activity);
            ring.setBackground(Sheet.shape(on ? 0x55000000 : 0, Sheet.px(activity, columns == 4 ? 8 : 12),
                    on ? Sheet.px(activity, 3) : 0, Sheet.SIGNAL));
            frame.addView(ring, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            FrameLayout tick = new FrameLayout(activity);
            tick.setBackground(Sheet.shape(on ? Sheet.SIGNAL : 0x660E0E0C, Sheet.px(activity, 11), Sheet.px(activity, 2), on ? Sheet.SIGNAL : Sheet.TEXT));
            if (on) tick.addView(Icons.view(activity, "check", Sheet.BG, 14));
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(Sheet.px(activity, 22), Sheet.px(activity, 22), Gravity.TOP | Gravity.START);
            p.setMargins(Sheet.px(activity, 6), Sheet.px(activity, 6), 0, 0);
            frame.addView(tick, p);
        }
        box.addView(frame);
        if (columns == 2) {
            TextView title = Sheet.text(activity, Labels.title(note), 13, done ? Sheet.MUTED : Sheet.TEXT, Sheet.BOLD);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            box.addView(title);
        }
        String said = Labels.title(note) + ("new".equals(state) ? ". Never opened" : done ? ". Done" : "");
        frame.setContentDescription(picked == null ? said : said + (picked.contains(id) ? ". Picked" : ". Not picked"));
        frame.setForeground(Sheet.ripple(activity, Sheet.px(activity, 12)));
        frame.setOnClickListener(v -> {
            if (host.selected() != null) {
                if (!host.selected().remove(id)) host.selected().add(id);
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

    /** A big cover that flips through the save's frames, with what to do next. */
    static void peek(Activity activity, JSONObject note, Host host) {
        String id = note.optString("id");
        List<String> frames = Labels.frames(note);
        Dialog[] dialog = new Dialog[1];
        LinearLayout content = Sheet.column(activity, 12);
        FrameLayout stage = new FrameLayout(activity);
        stage.setBackground(Sheet.shape(Sheet.BG, Sheet.px(activity, 16), 0, 0));
        stage.setClipToOutline(true);
        ImageView picture = new ImageView(activity);
        picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
        stage.addView(picture, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout ticks = new LinearLayout(activity);
        ticks.setPadding(Sheet.px(activity, 10), Sheet.px(activity, 10), Sheet.px(activity, 10), 0);
        for (int i = 0; i < frames.size(); i++) {
            View t = new View(activity);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, Sheet.px(activity, 3), 1);
            if (i > 0) p.leftMargin = Sheet.px(activity, 4);
            ticks.addView(t, p);
        }
        stage.addView(ticks, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));
        View shade = new View(activity);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x000E0E0C, 0xD90E0E0C}));
        stage.addView(shade, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Sheet.px(activity, 120), Gravity.BOTTOM));
        TextView title = Sheet.text(activity, Labels.title(note), 22, Sheet.TEXT, Sheet.HEAD);
        title.setPadding(Sheet.px(activity, 14), 0, Sheet.px(activity, 14), Sheet.px(activity, 12));
        title.setMaxLines(2);
        stage.addView(title, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        int height = Math.round(activity.getResources().getDisplayMetrics().heightPixels * 0.46f);
        content.addView(stage, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height));
        stage.setContentDescription(frames.size() > 1 ? frames.size() + " frames, flipping" : "Cover");

        Handler main = new Handler(Looper.getMainLooper());
        int[] at = {0};
        int width = activity.getResources().getDisplayMetrics().widthPixels;
        Runnable[] flip = new Runnable[1];
        flip[0] = () -> {
            if (frames.isEmpty()) return;
            Images.load(picture, frames.get(at[0]), width);
            for (int i = 0; i < ticks.getChildCount(); i++) {
                ticks.getChildAt(i).setBackground(Sheet.shape(i == at[0] ? Sheet.TEXT : 0x66F2EFE8, Sheet.px(activity, 2), 0, 0));
            }
            at[0] = (at[0] + 1) % frames.size();
            if (frames.size() > 1) main.postDelayed(flip[0], 700);
        };
        flip[0].run();
        // A finger on the picture scrubs through the frames.
        stage.setOnTouchListener((v, e) -> {
            if (frames.size() < 2) return false;
            main.removeCallbacks(flip[0]);
            int i = Math.max(0, Math.min(frames.size() - 1, (int) (e.getX() / Math.max(1, v.getWidth()) * frames.size())));
            at[0] = i;
            Images.load(picture, frames.get(i), width);
            for (int k = 0; k < ticks.getChildCount(); k++) {
                ticks.getChildAt(k).setBackground(Sheet.shape(k == i ? Sheet.TEXT : 0x66F2EFE8, Sheet.px(activity, 2), 0, 0));
            }
            if (e.getActionMasked() == MotionEvent.ACTION_UP || e.getActionMasked() == MotionEvent.ACTION_CANCEL) main.postDelayed(flip[0], 1200);
            return true;
        });

        String summary = note.optString("summary", "");
        if (!summary.isEmpty() && !"null".equals(summary)) {
            TextView words = Sheet.text(activity, summary, 14, Sheet.MUTED, Sheet.BODY);
            words.setMaxLines(4);
            words.setEllipsize(TextUtils.TruncateAt.END);
            content.addView(words);
        }
        boolean done = "done".equals(note.optString("user_state"));
        dialog[0] = new Sheet(activity).view(content)
                .primary("Open", () -> NoteActivity.open(activity, id))
                .secondary(done ? "Not done after all" : "Mark done", () -> {
                    Vault.get(activity).setState(id, done ? "opened" : "done");
                    host.changed();
                })
                .link("Remind me", () -> ReminderViews.pick(activity, id, host::changed))
                .create();
        dialog[0].setOnDismissListener(d -> main.removeCallbacks(flip[0]));
        Dialogs.show(activity, dialog[0]);
    }
}
