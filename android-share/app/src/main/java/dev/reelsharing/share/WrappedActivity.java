package dev.reelsharing.share;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/** Reel Wrapped: a month of saves, or all of them, as full-screen cards. Tap right or left to move. */
public final class WrappedActivity extends Activity {
    /** One card; a personal one can't be shared. */
    private static final class Card {
        View view;
        boolean shareable;
        Runnable enter = () -> { };
    }

    private JSONArray notes;
    private List<String> months;
    private String month;            // null: everything
    private int at;
    private final List<Card> cards = new ArrayList<>();
    private LinearLayout progress;
    private LinearLayout periods;
    private FrameLayout stage;
    private TextView share;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        notes = Vault.get(this).notes();
        months = Wrapped.months(notes, TimeZone.getDefault());
        if (Wrapped.counted(notes) < Wrapped.MIN_SAVES) {
            finish();
            return;
        }
        month = state != null ? state.getString("month") : months.isEmpty() ? null : months.get(0);
        at = state == null ? 0 : state.getInt("at");
        frame();
        build();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("month", month);
        state.putInt("at", at);
    }

    // ── The frame around the cards ─────────────────────────────────────────

    @SuppressLint("ClickableViewAccessibility")   // performClick runs for a tap anywhere; the halves only pick a direction
    private void frame() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Sheet.BG);
        int side = Sheet.px(this, 20);
        progress = new LinearLayout(this);
        root.addView(progress, Sheet.wide(this, 0));

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        periods = new LinearLayout(this);
        android.widget.HorizontalScrollView strip = new android.widget.HorizontalScrollView(this);
        strip.setHorizontalScrollBarEnabled(false);
        strip.addView(periods);
        bar.addView(strip, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView close = Sheet.text(this, "✕", 20, Sheet.TEXT, Sheet.BOLD);
        close.setGravity(Gravity.CENTER);
        close.setContentDescription("Close");
        close.setOnClickListener(v -> finish());
        bar.addView(close, new LinearLayout.LayoutParams(Sheet.px(this, 44), Sheet.px(this, 44)));
        root.addView(bar, Sheet.wide(this, 12));

        stage = new FrameLayout(this);
        float[] x = new float[1];
        stage.setOnTouchListener((v, event) -> {
            x[0] = event.getX();
            return false;
        });
        stage.setOnClickListener(v -> move(x[0] < stage.getWidth() / 3f ? -1 : 1));
        root.addView(stage, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        share = Sheet.button(this, "Share this card", false, v -> share());
        root.addView(share, Sheet.wide(this, 12));
        root.setPadding(side, Sheet.px(this, 10), side, Sheet.px(this, 14));
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            int top;
            int bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                top = bars.top;
                bottom = bars.bottom;
            } else {
                top = legacyTop(insets);
                bottom = legacyBottom(insets);
            }
            root.setPadding(side, top + Sheet.px(this, 10), side, bottom + Sheet.px(this, 14));
            return insets;
        });
        setContentView(root);
    }

    @SuppressWarnings("deprecation")
    private static int legacyTop(WindowInsets insets) {
        return insets.getSystemWindowInsetTop();
    }

    @SuppressWarnings("deprecation")
    private static int legacyBottom(WindowInsets insets) {
        return insets.getSystemWindowInsetBottom();
    }

    private void build() {
        periods.removeAllViews();
        for (String m : months) {
            periods.addView(CollectionViews.chip(this, name(m), m.equals(month), v -> period(m)));
        }
        periods.addView(CollectionViews.chip(this, "All time", month == null, v -> period(null)));
        cards.clear();
        Wrapped w = Wrapped.of(notes, month, System.currentTimeMillis(), TimeZone.getDefault());
        if (w == null) {
            finish();
            return;
        }
        fill(w);
        progress.removeAllViews();
        for (int i = 0; i < cards.size(); i++) {
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, Sheet.px(this, 3), 1);
            if (i > 0) size.leftMargin = Sheet.px(this, 4);
            progress.addView(new View(this), size);
        }
        at = Math.min(at, cards.size() - 1);
        show();
    }

    private void period(String value) {
        month = value;
        at = 0;
        build();
    }

    private void move(int by) {
        int next = at + by;
        if (next >= cards.size()) {
            finish();
            return;
        }
        at = Math.max(0, next);
        show();
    }

    private void show() {
        Card card = cards.get(at);
        stage.removeAllViews();
        stage.addView(card.view, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        stage.setContentDescription("Card " + (at + 1) + " of " + cards.size() + ". Tap for the next one.");
        for (int i = 0; i < progress.getChildCount(); i++) {
            progress.getChildAt(i).setBackground(Sheet.shape(i <= at ? Sheet.TEXT : Sheet.LINE, Sheet.px(this, 2), 0, 0));
        }
        share.setVisibility(card.shareable ? View.VISIBLE : View.INVISIBLE);
        card.view.setAlpha(0);
        card.view.setTranslationY(Sheet.px(this, 14));
        card.view.animate().alpha(1).translationY(0).setDuration(260).setInterpolator(new DecelerateInterpolator()).start();
        card.enter.run();
    }

    // ── The cards ──────────────────────────────────────────────────────────

    private void fill(Wrapped w) {
        String when = month == null ? "all time" : name(month);
        // 1: a contact sheet of what was saved.
        LinearLayout sheet = card("Reel Wrapped  ·  " + when, false, () -> { });
        sheet.addView(Sheet.text(this, month == null ? "Everything you saved" : "Your " + name(month) + ", in saves",
                44, Sheet.TEXT, Sheet.HEAD), Sheet.wide(this, 0));
        sheet.addView(covers(), Sheet.wide(this, 24));

        // 2: how much.
        TextView number = Sheet.text(this, String.valueOf(w.saves), 150, Sheet.TEXT, Sheet.HEAD);
        number.setIncludeFontPadding(false);
        LinearLayout total = card("You saved", true, () -> count(number, w.saves));
        total.addView(number);
        total.addView(Sheet.text(this, "reels and videos", 30, Sheet.TEXT, Sheet.HEAD));
        if (w.minutes > 0) {
            total.addView(Sheet.text(this, "That's " + length(w.minutes) + " of video.", 17, Sheet.MUTED, Sheet.BODY), Sheet.wide(this, 14));
        }

        // 3: what about.
        if (!w.topics.isEmpty()) {
            LinearLayout topics = card("Mostly about", true, () -> { });
            int most = w.topics.get(0).getValue();
            for (int i = 0; i < Math.min(5, w.topics.size()); i++) {
                Map.Entry<String, Integer> t = w.topics.get(i);
                TextView name = Sheet.text(this, t.getKey(), i == 0 ? 42 : 26, i == 0 ? Sheet.SIGNAL : Sheet.TEXT, Sheet.HEAD);
                name.setMaxLines(2);
                topics.addView(name, Sheet.wide(this, i == 0 ? 0 : 18));
                topics.addView(Bars.of(this, t.getValue() / (float) most, i == 0), Sheet.wide(this, 6));
                topics.addView(ChatViews.mono(this, t.getValue() + (t.getValue() == 1 ? " SAVE" : " SAVES"), Sheet.MUTED), Sheet.wide(this, 6));
            }
        }

        // 4: what's new.
        if (w.rising != null) {
            LinearLayout rising = card("On the rise", true, () -> { });
            rising.addView(Sheet.text(this, w.rising, 54, Sheet.SIGNAL, Sheet.HEAD));
            rising.addView(Sheet.text(this, w.risingBefore == 0
                    ? w.risingNow + " saves, from none the month before."
                    : w.risingNow + " saves, up from " + w.risingBefore + " the month before.", 18, Sheet.MUTED, Sheet.BODY), Sheet.wide(this, 14));
        }

        // 5: saved and done.
        TextView did = Sheet.text(this, String.valueOf(w.acted), 150, Sheet.TEXT, Sheet.HEAD);
        did.setIncludeFontPadding(false);
        LinearLayout done = card("You did something with", true, () -> count(did, w.acted));
        done.addView(did);
        done.addView(Sheet.text(this, "of " + w.saves + " saves", 30, Sheet.TEXT, Sheet.HEAD));
        done.addView(Bars.of(this, w.acted / (float) w.saves, true), Sheet.wide(this, 20));
        done.addView(Sheet.text(this, w.neverOpened == 0 ? "You opened every one of them."
                : w.neverOpened + (w.neverOpened == 1 ? " is" : " are") + " still unopened.", 17, Sheet.MUTED, Sheet.BODY), Sheet.wide(this, 14));

        // 6: when.
        LinearLayout hours = card("When you save", true, () -> { });
        hours.addView(Sheet.text(this, (w.weekday == null ? "" : w.weekday + "s. ") + w.dayPart() + "s.", 48, Sheet.TEXT, Sheet.HEAD));
        hours.addView(clock(w.hours), Sheet.wide(this, 30));
        LinearLayout scale = new LinearLayout(this);
        for (String h : new String[]{"00", "06", "12", "18"}) {
            scale.addView(ChatViews.mono(this, h, Sheet.MUTED), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        hours.addView(scale, Sheet.wide(this, 8));

        // 7: the one left behind.
        if (w.forgotten != null) {
            String id = w.forgotten.optString("id");
            LinearLayout old = card("Still waiting since " + day(Times.parse(w.forgotten.optString("created_at"))), false, () -> { });
            ImageView cover = new ImageView(this);
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cover.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(this, 10), 0, 0));
            cover.setClipToOutline(true);
            old.addView(cover, new LinearLayout.LayoutParams(Sheet.px(this, 150), Sheet.px(this, 210)));
            Images.load(cover, Labels.cover(w.forgotten), Sheet.px(this, 220));
            TextView title = Sheet.text(this, Labels.title(w.forgotten), 28, Sheet.TEXT, Sheet.HEAD);
            title.setMaxLines(3);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            old.addView(title, Sheet.wide(this, 18));
            old.addView(Sheet.button(this, "Open it now", true, v -> {
                if (Vault.get(this).note(id) == null) toast("This save was deleted."); else NoteActivity.open(this, id);
            }), Sheet.wide(this, 20));
        }

        // 8: the one line, and everything on one card to share.
        LinearLayout type = card("You are", true, () -> { });
        type.addView(Sheet.text(this, w.type, 54, Sheet.SIGNAL, Sheet.HEAD));
        type.addView(Sheet.text(this, w.typeWhy, 18, Sheet.TEXT, Sheet.BODY), Sheet.wide(this, 12));
        LinearLayout facts = Sheet.column(this, 10);
        facts.addView(fact("SAVED", String.valueOf(w.saves)));
        if (w.minutes > 0) facts.addView(fact("VIDEO", length(w.minutes)));
        if (!w.topics.isEmpty()) facts.addView(fact("TOP TOPIC", w.topics.get(0).getKey()));
        facts.addView(fact("DONE", w.acted + " of " + w.saves));
        type.addView(facts, Sheet.wide(this, 34));
    }

    /** A card's column, under its label, with the app's name at the bottom. */
    private LinearLayout card(String label, boolean shareable, Runnable enter) {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Sheet.BG);
        page.setPadding(0, Sheet.px(this, 20), 0, 0);
        page.addView(Sheet.label(this, label, Sheet.TEXT));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.CENTER_VERTICAL);
        page.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        page.addView(ChatViews.mono(this, "REELSHARING  ·  " + (month == null ? "ALL TIME" : name(month).toUpperCase(Locale.getDefault())), Sheet.MUTED));
        Card card = new Card();
        card.view = page;
        card.shareable = shareable;
        card.enter = enter;
        cards.add(card);
        return body;
    }

    private View covers() {
        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(4);
        int gap = Sheet.px(this, 4);
        int width = (getResources().getDisplayMetrics().widthPixels - Sheet.px(this, 40)) / 4 - gap;
        int shown = 0;
        for (int i = 0; i < notes.length() && shown < 12; i++) {
            JSONObject note = notes.optJSONObject(i);
            String url = note == null ? null : Labels.cover(note);
            if (url == null || (month != null
                    && !month.equals(Wrapped.month(Times.parse(note.optString("created_at")), TimeZone.getDefault())))) continue;
            ImageView cover = new ImageView(this);
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cover.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(this, 4), 0, 0));
            cover.setClipToOutline(true);
            GridLayout.LayoutParams size = new GridLayout.LayoutParams();
            size.width = width;
            size.height = Math.round(width * 1.35f);
            size.setMargins(0, 0, gap, gap);
            grid.addView(cover, size);
            Images.load(cover, url, width);
            shown++;
        }
        return grid;
    }

    private View clock(int[] hours) {
        int most = 1;
        int best = 0;
        for (int h = 0; h < 24; h++) {
            most = Math.max(most, hours[h]);
            if (hours[h] > hours[best]) best = h;
        }
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.BOTTOM);
        row.setMinimumHeight(Sheet.px(this, 140));
        for (int h = 0; h < 24; h++) {
            View bar = new View(this);
            bar.setBackground(Sheet.shape(h == best ? Sheet.SIGNAL : hours[h] > 0 ? Sheet.TEXT : Sheet.LINE, Sheet.px(this, 2), 0, 0));
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0,
                    Math.max(Sheet.px(this, 3), Math.round(Sheet.px(this, 140) * hours[h] / (float) most)), 1);
            if (h > 0) size.leftMargin = Sheet.px(this, 3);
            row.addView(bar, size);
        }
        row.setContentDescription("Most saves around " + best + ":00");
        return row;
    }

    private View fact(String name, String value) {
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.addView(ChatViews.mono(this, name, Sheet.MUTED), new LinearLayout.LayoutParams(
                Sheet.px(this, 110), ViewGroup.LayoutParams.WRAP_CONTENT));
        line.addView(Sheet.text(this, value, 19, Sheet.TEXT, Sheet.HEAD),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return line;
    }

    /** Counts up to the number. With animations turned off on the phone it's simply there. */
    private void count(TextView view, int to) {
        ValueAnimator up = ValueAnimator.ofInt(0, to);
        up.setDuration(700);
        up.setInterpolator(new DecelerateInterpolator(2));
        up.addUpdateListener(a -> view.setText(String.valueOf(a.getAnimatedValue())));
        up.start();
    }

    // ── Words ──────────────────────────────────────────────────────────────

    private static String name(String month) {
        Calendar c = Calendar.getInstance();
        c.clear();
        c.set(Integer.parseInt(month.substring(0, 4)), Integer.parseInt(month.substring(5)) - 1, 1);
        boolean thisYear = c.get(Calendar.YEAR) == Calendar.getInstance().get(Calendar.YEAR);
        return new SimpleDateFormat(thisYear ? "LLLL" : "LLLL yyyy", Locale.getDefault()).format(c.getTime());
    }

    private static String day(long at) {
        return new SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(new java.util.Date(at));
    }

    private static String length(int minutes) {
        if (minutes < 60) return minutes + (minutes == 1 ? " minute" : " minutes");
        int hours = minutes / 60;
        int rest = minutes % 60;
        return hours + (hours == 1 ? " hour" : " hours") + (rest == 0 ? "" : " " + rest + " min");
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    // ── Sharing ────────────────────────────────────────────────────────────

    /** The card as it looks, with room around it, as a picture. */
    private void share() {
        View view = cards.get(at).view;
        if (view.getWidth() == 0 || view.getHeight() == 0) return;
        int pad = Sheet.px(this, 24);
        Bitmap picture = Bitmap.createBitmap(view.getWidth() + 2 * pad, view.getHeight() + 2 * pad, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(picture);
        canvas.drawColor(Sheet.BG);
        canvas.translate(pad, pad);
        view.draw(canvas);
        ReelClient.FETCH.execute(() -> {
            try {
                File file = WrappedImage.file(this);
                try (FileOutputStream out = new FileOutputStream(file)) {
                    picture.compress(Bitmap.CompressFormat.PNG, 100, out);
                }
                runOnUiThread(() -> { if (!isDestroyed()) send(); });
            } catch (java.io.IOException e) {
                runOnUiThread(() -> { if (!isDestroyed()) toast("Couldn't make the picture."); });
            }
        });
    }

    private void send() {
        Uri uri = WrappedImage.uri(this);
        Intent send = new Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        send.setClipData(ClipData.newRawUri("Reel Wrapped", uri));   // carries the permission through the chooser
        startActivity(Intent.createChooser(send, "Share your card"));
    }
}
