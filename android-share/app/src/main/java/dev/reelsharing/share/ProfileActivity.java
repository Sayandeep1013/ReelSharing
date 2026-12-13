package dev.reelsharing.share;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;

import java.util.List;
import java.util.Map;

/** "What you're into": topics with scores, as a map or a list, and the way to Wrapped (docs/profile.md). */
public final class ProfileActivity extends Activity {
    private static final String EXTRA_TOPIC = "topic";
    /** Opened as the You tab: the tab bar below, the menu above, no back arrow. */
    static final String EXTRA_TAB = "you_tab";

    private Screen screen;
    private String topic;        // set: the page of one topic
    private boolean list;
    private boolean tab;

    static void topic(Context context, String name) {
        context.startActivity(new Intent(context, ProfileActivity.class).putExtra(EXTRA_TOPIC, name));
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        topic = getIntent().getStringExtra(EXTRA_TOPIC);
        tab = topic == null && getIntent().getBooleanExtra(EXTRA_TAB, false);
        screen = tab ? new Screen(this, null, Nav.bar(this, Nav.YOU)) : new Screen(this);
        if (tab) {
            // Swipe right to go back to Ask; there's nothing to the right of You, so that way only gives a little.
            screen.pager(new Gestures.Pager() {
                @Override public boolean can(int dir) {
                    return dir < 0;
                }

                @Override public boolean go(int dir) {
                    Nav.go(ProfileActivity.this, Nav.ASK);
                    return false;
                }
            });
        }
        list = state != null && state.getBoolean("list");
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("list", list);
    }

    @Override protected void onResume() {
        super.onResume();
        screen.settle();
        render();
    }

    @Override protected void onDestroy() {
        Dialogs.closeAll(this);
        super.onDestroy();
    }

    private void render() {
        JSONArray notes = Vault.get(this).notes();
        List<Interests.Topic> topics = Interests.topics(notes, new ChatStore(this).asked(), System.currentTimeMillis());
        int y = screen.scroll.getScrollY();
        screen.clear();
        screen.add(tab ? Headers.top(this) : Headers.back(this, "BACK"), 0);
        if (topic == null) all(notes, topics); else one(Interests.find(topics, topic));
        Scrolls.keep(screen.scroll, y);
    }

    // ── Every topic ────────────────────────────────────────────────────────

    private void all(JSONArray notes, List<Interests.Topic> topics) {
        screen.add(tab ? lead(topics) : Sheet.text(this, "What you're into", 30, Sheet.TEXT, Sheet.HEAD), tab ? 4 : 18);
        // The tab is the mockup's: the sentence, the map, Wrapped, memory. The page from the menu explains more.
        if (!tab) screen.add(Sheet.text(this, "A guess from what you save, open, finish and ask about. Worked out on this phone.",
                15, Sheet.MUTED, Sheet.BODY), 10);
        if (!tab) screen.add(wrapped(Wrapped.counted(notes)), 22);
        if (topics.isEmpty()) {
            screen.add(Sheet.text(this, "Topics appear here once your saves have been read.", 15, Sheet.MUTED, Sheet.BODY), 24);
            if (tab) extras(notes);
            return;
        }
        if (tab) {
            screen.add(Gestures.keepOff(new TopicMap(this, topics, name -> topic(this, name))), 8);
            extras(notes);
            return;
        }
        LinearLayout tabs = new LinearLayout(this);
        tabs.addView(CollectionViews.chip(this, "Map", !list, v -> show(false)));
        tabs.addView(CollectionViews.chip(this, "List", list, v -> show(true)));
        screen.add(tabs, 26);
        if (!list) {
            screen.add(Gestures.keepOff(new TopicMap(this, topics, name -> topic(this, name))), 14);
            screen.add(Sheet.text(this, "Lines join topics that share saves. Drag one, or tap it to open it.", 13, Sheet.MUTED, Sheet.BODY), 12);
            return;
        }
        LinearLayout rows = Sheet.column(this, 18);
        LinearLayout early = Sheet.column(this, 0);
        for (Interests.Topic t : topics) {
            if (t.score >= 0) rows.addView(bar(t)); else early.addView(small(t));
        }
        if (rows.getChildCount() > 0) screen.add(rows, 20);
        if (early.getChildCount() > 0) {
            screen.add(Sheet.label(this, "Too early to say", Sheet.TEXT), 32);
            screen.add(Sheet.text(this, "A topic gets a score from " + Interests.MIN_SAVES + " saves.", 14, Sheet.MUTED, Sheet.BODY), 8);
            screen.add(early, 10);
        }
        if (tab) extras(notes);
    }

    /** "Mostly esports. Then chess and animation." from the strongest topics. */
    private TextView lead(List<Interests.Topic> topics) {
        List<Interests.Topic> top = new java.util.ArrayList<>();
        for (Interests.Topic t : topics) if (t.score >= 0 && top.size() < 3) top.add(t);
        if (top.isEmpty() && !topics.isEmpty()) top.add(topics.get(0));
        String loud = top.isEmpty() ? "Nothing to go on yet." : "Mostly " + top.get(0).name.toLowerCase(java.util.Locale.getDefault()) + ".";
        String quiet = top.size() == 3 ? "Then " + top.get(1).name + " and " + top.get(2).name + "."
                : top.size() == 2 ? "Then " + top.get(1).name + "." : top.isEmpty() ? "Save a few reels." : "";
        android.text.SpannableStringBuilder text = new android.text.SpannableStringBuilder(loud + (quiet.isEmpty() ? "" : " " + quiet));
        if (!quiet.isEmpty()) text.setSpan(new android.text.style.ForegroundColorSpan(Sheet.MUTED), loud.length() + 1, text.length(), 0);
        return Sheet.text(this, text, 27, Sheet.TEXT, Sheet.HEAD_SEMI);
    }

    /** Below the map on the You tab: Wrapped and what the chat remembers. */
    private void extras(JSONArray notes) {
        screen.add(Sheet.text(this, "Reel Wrapped", 25, Sheet.TEXT, Sheet.HEAD), 30);
        screen.add(wrapped(Wrapped.counted(notes)), 10);
        screen.add(Sheet.text(this, "What I know about you", 25, Sheet.TEXT, Sheet.HEAD), 30);
        LinearLayout row = Rows.link(this, "brain", "What the chat remembers", "Tell the chat, or add something yourself", null,
                v -> startActivity(new Intent(this, MemoryActivity.class)));
        screen.add(row, 6);
    }

    private void show(boolean asList) {
        list = asList;
        render();
    }

    private View bar(Interests.Topic t) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.BOTTOM);
        line.addView(Sheet.text(this, t.name, 17, Sheet.TEXT, Sheet.BOLD),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        line.addView(Sheet.text(this, String.valueOf(t.score), 22, t.score == 100 ? Sheet.SIGNAL : Sheet.TEXT, Sheet.HEAD));
        box.addView(line);
        box.addView(Bars.of(this, t.score / 100f, t.score == 100), Sheet.wide(this, 6));
        box.addView(ChatViews.mono(this, saves(t.saves.size()), Sheet.MUTED), Sheet.wide(this, 6));
        box.setOnClickListener(v -> topic(this, t.name));
        box.setContentDescription(t.name + ", score " + t.score + " of 100, " + t.saves.size() + " saves");
        return box;
    }

    private View small(Interests.Topic t) {
        LinearLayout line = new LinearLayout(this);
        line.setPadding(0, Sheet.px(this, 11), 0, Sheet.px(this, 11));
        line.addView(Sheet.text(this, t.name, 15, Sheet.TEXT, Sheet.BODY),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        line.addView(ChatViews.mono(this, saves(t.saves.size()), Sheet.MUTED));
        line.setOnClickListener(v -> topic(this, t.name));
        return line;
    }

    private static String saves(int n) {
        return n + (n == 1 ? " SAVE" : " SAVES");
    }

    /** The mockup's Wrapped card: ten little frames filling in orange, and how many saves are left. */
    private View wrapped(int saves) {
        LinearLayout card = new LinearLayout(this);
        card.setGravity(Gravity.CENTER_VERTICAL);
        int pad = Sheet.px(this, 16);
        card.setPadding(pad, pad, pad, pad);
        card.setBackground(Sheet.shape(Sheet.SURFACE, Sheet.px(this, 16), 0, 0));
        card.setForeground(Sheet.ripple(this, Sheet.px(this, 16)));
        boolean ready = saves >= Wrapped.MIN_SAVES;
        android.widget.GridLayout reel = new android.widget.GridLayout(this);
        reel.setColumnCount(5);
        for (int i = 0; i < Wrapped.MIN_SAVES; i++) {
            View frame = new View(this);
            frame.setBackground(Sheet.shape(i < saves ? Sheet.SIGNAL : Sheet.LINE, Sheet.px(this, 3), 0, 0));
            android.widget.GridLayout.LayoutParams p = new android.widget.GridLayout.LayoutParams();
            p.width = Sheet.px(this, 13);
            p.height = Sheet.px(this, 18);
            p.setMargins(0, 0, i % 5 == 4 ? 0 : Sheet.px(this, 4), i < 5 ? Sheet.px(this, 4) : 0);
            reel.addView(frame, p);
        }
        card.addView(reel);
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(Sheet.px(this, 16), 0, 0, 0);
        int left = Wrapped.MIN_SAVES - saves;
        words.addView(Sheet.text(this, ready ? "Your story is ready" : left + (left == 1 ? " more save" : " more saves"), 24, Sheet.TEXT, Sheet.HEAD));
        TextView under = Sheet.text(this, ready ? "Your saves as a story." : "Then your story is ready.", 14, Sheet.MUTED, Sheet.BODY);
        under.setPadding(0, Sheet.px(this, 4), 0, 0);
        words.addView(under);
        card.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        card.setContentDescription("Reel Wrapped. " + (ready ? "Your story is ready" : left + " more saves, then your story is ready"));
        card.setOnClickListener(v -> {
            if (ready) startActivity(new Intent(this, WrappedActivity.class));
            else android.widget.Toast.makeText(this, "Save " + left + " more to open it", android.widget.Toast.LENGTH_SHORT).show();
        });
        return card;
    }

    // ── One topic ──────────────────────────────────────────────────────────

    private void one(Interests.Topic t) {
        screen.add(Sheet.text(this, topic, 32, Sheet.TEXT, Sheet.HEAD), 20);
        if (t == null) {
            screen.add(Sheet.text(this, "No saves on this any more.", 15, Sheet.MUTED, Sheet.BODY), 12);
            return;
        }
        if (t.score >= 0) {
            screen.add(Sheet.text(this, String.valueOf(t.score), 64, t.score == 100 ? Sheet.SIGNAL : Sheet.TEXT, Sheet.HEAD), 10);
            screen.add(Sheet.text(this, "Out of 100, next to your strongest topic. It's a guess from your saves, and what you "
                    + "did counts half as much after 60 days.", 14, Sheet.MUTED, Sheet.BODY), 2);
            LinearLayout why = Sheet.column(this, 10);
            why.addView(part("Saved", t.saved, t.points));
            why.addView(part("Opened", t.opened, t.points));
            why.addView(part("Ticked off or done", t.done, t.points));
            why.addView(part("Asked about in chat", t.asked, t.points));
            screen.add(why, 18);
        } else {
            screen.add(Sheet.text(this, "Too early for a score: that takes " + Interests.MIN_SAVES + " saves.",
                    14, Sheet.MUTED, Sheet.BODY), 10);
        }
        screen.add(Sheet.label(this, saves(t.saves.size()), Sheet.TEXT), 30);
        LinearLayout rows = Sheet.column(this, 10);
        Map<String, String> names = SaveRows.names(Vault.get(this));
        for (int i = 0; i < t.saves.size(); i++) rows.addView(SaveRows.row(this, t.saves.get(i), names, this::render));
        screen.add(rows, 14);
    }

    private View part(String name, double points, double all) {
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.addView(Sheet.text(this, name, 14, Sheet.TEXT, Sheet.BODY), new LinearLayout.LayoutParams(
                Sheet.px(this, 150), ViewGroup.LayoutParams.WRAP_CONTENT));
        float share = all <= 0 ? 0 : (float) (points / all);
        line.addView(Bars.of(this, share, false), new LinearLayout.LayoutParams(0, Sheet.px(this, 4), 1));
        TextView percent = ChatViews.mono(this, Math.round(share * 100) + "%", Sheet.MUTED);
        percent.setGravity(Gravity.END);
        line.addView(percent, new LinearLayout.LayoutParams(Sheet.px(this, 44), ViewGroup.LayoutParams.WRAP_CONTENT));
        return line;
    }
}
