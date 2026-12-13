package dev.reelsharing.share;

import android.Manifest;
import android.app.Activity;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.text.TextWatcher;
import android.text.Editable;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.content.res.ColorStateList;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;

/**
 * The full app behind the launcher icon: your vault on the phone. What's new since
 * your last visit, what to do next, and every save. Sharing from other apps still
 * goes through the quick {@link ShareActivity} popup.
 */
public final class MainActivity extends Activity {
    private static final long POLL_MS = 6000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable poll = () -> load(false, false);
    private ReelClient client;
    private Screen screen;
    private JSONObject recap;
    private JSONArray notes;
    private JSONArray collections;              // as drawn in the strip, with counts
    private java.util.Map<String, String> collectionNames;
    private String filter = "all";
    private java.util.Set<String> selected;   // picking saves on the Saves tab
    private String tab = Nav.HOME;
    private FrameLayout navSlot;
    private int drawnSignal;
    private boolean focusSearch;
    private String query = "";
    private LinearLayout savesBox;
    private boolean loading;
    private boolean waitingForLogin;
    private int generation;
    private TextView updateBadge;

    // Loading feedback: the vault never sits on a bare spinner.
    private static final int SYNC_IDLE = 0, SYNC_LOADING = 1, SYNC_FAILED = 2;
    private final Runnable tick = this::onLoadingTick;
    private int syncState = SYNC_IDLE;
    private boolean announceSync;     // show "updating…" for this load (not for quiet polls)
    private long loadStartedAt;
    private TextView syncLine;
    private TextView skeletonNote;
    private TextView skeletonTimer;
    private ProgressBar skeletonBar;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        client = new ReelClient(getApplicationContext());
        navSlot = new FrameLayout(this);
        screen = new Screen(this, null, navSlot);
        // Swipe sideways between Home, Saves and Ask; the page follows your finger.
        screen.pager(new Gestures.Pager() {
            @Override public boolean can(int dir) {
                int at = TABS.indexOf(tab) + dir;
                return notes != null && recap != null && selected == null && at >= 0 && at <= TABS.size();
            }

            @Override public boolean go(int dir) {
                int at = TABS.indexOf(tab) + dir;
                if (at == TABS.size()) {   // past Ask: the You tab, its own screen
                    Nav.go(MainActivity.this, Nav.YOU);
                    return false;
                }
                open(TABS.get(at));
                return true;
            }
        });
        tab = startTab(getIntent().getStringExtra(Nav.EXTRA_TAB));
        if (state != null) {
            filter = state.getString("filter", "all");
            if (!"new".equals(filter) && !"done".equals(filter)) filter = "all";
            tab = startTab(state.getString("tab"));
            waitingForLogin = state.getBoolean("waitingForLogin");
        }
        if (!ReelClient.configured()) {
            message("Not configured", "This build needs the ReelSharing API and Supabase settings.");
            return;
        }
        start();
        UpdateNotice.maybeCheck(getApplicationContext(), () -> ui(this::showUpdateBadge));
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (ShareActivity.AUTH_RETURNED.equals(intent.getAction())) {
            waitingForLogin = false;
            start();
        } else if (intent.getStringExtra(Nav.EXTRA_TAB) != null && notes != null && recap != null) {
            open(intent.getStringExtra(Nav.EXTRA_TAB));   // the screen itself slides in (from You): no second slide
        } else if (intent.getStringExtra(Nav.EXTRA_TAB) != null) {
            tab = startTab(intent.getStringExtra(Nav.EXTRA_TAB));
        }
    }

    /** The vault is on screen: UpdatedReceiver says "Updated" here instead of a notification. */
    static volatile boolean visible;

    @Override protected void onResume() {
        super.onResume();
        visible = true;
        screen.settle();   // the page may have slid away when you swiped over to You
        String updatedTo = UpdatedReceiver.takeUpdatedTo(this);
        if (updatedTo != null) Toast.makeText(this, "Updated to " + updatedTo, Toast.LENGTH_SHORT).show();
        if (!ReelClient.configured()) return;
        if (!client.hasSession()) {
            if (notes != null) { notes = null; showSignedOut(); } // signed out elsewhere
            return;
        }
        if (waitingForLogin) {
            waitingForLogin = false;
            start();
        } else if (notes != null) {
            Vault.get(this).visit();   // back after 30+ minutes counts as a new visit
            if (drawnSignal != Sheet.SIGNAL && recap != null) render();   // a new colour picked in Settings
            renderLocal();             // changes made inside a save show at once
            load(true, false);         // then catch up quietly
        }
    }

    /** Back: stop picking, then back to Home, then leave. */
    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (selected != null) {
            selected = null;
            render();
        } else if (notes != null && recap != null && !Nav.HOME.equals(tab)) {
            show(Nav.HOME);
        } else {
            super.onBackPressed();
        }
    }

    @Override protected void onPause() {
        Snack.dismiss();
        visible = false;
        handler.removeCallbacks(poll);
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("filter", filter);
        state.putString("tab", tab);
        state.putBoolean("waitingForLogin", waitingForLogin);
    }

    private void start() {
        if (!client.hasSession()) {
            showSignedOut();
            return;
        }
        Vault vault = Vault.get(this);
        vault.visit();
        SyncJob.keepFresh(getApplicationContext());
        if (vault.ready()) {
            // The vault lives on the phone: open instantly, and catch up without a word.
            notes = vault.notes();
            recap = vault.recap();
            collections = vault.collections();
            announceSync = false;
            syncState = SYNC_IDLE;
            render();
        } else {
            // First open on this phone: nothing to show yet, so show honest progress.
            announceSync = true;
            syncState = SYNC_LOADING;
            loadStartedAt = System.currentTimeMillis();
            showSkeleton();
        }
        load(true, true);
        ChatSync.soon(this, () -> { if (Nav.ASK.equals(tab) && notes != null && recap != null) render(); });
        askForNotifications();
    }

    /**
     * Android 13+: "Saved to your vault" is a notification. Ask once, here in the app,
     * never during a share (that used to hold the share popup over your feed).
     */
    private void askForNotifications() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return;
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return;
        SharedPreferences prefs = getSharedPreferences("share", MODE_PRIVATE);
        if (prefs.getBoolean("askedNotifications", false)) return;
        prefs.edit().putBoolean("askedNotifications", true).apply();
        requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 703);
    }

    /** The ↻ button and "tap to retry": a load the user asked for, so show its progress. */
    private void refresh() {
        if (loading) return;
        announceSync = true;
        load(false, false);
        render();
    }

    /** visit: count this as a new visit. firstLoad: show errors full-screen. */
    private void load(boolean visit, boolean firstLoad) {
        if (loading) return;
        loading = true;
        loadStartedAt = System.currentTimeMillis();
        if (announceSync) syncState = SYNC_LOADING;
        handler.removeCallbacks(poll);
        handler.removeCallbacks(tick);
        handler.postDelayed(tick, 1000);
        final int ticket = ++generation;
        final Vault vault = Vault.get(this);
        ReelClient.FETCH.execute(this::refreshAiBanner);
        ReelClient.FETCH.execute(() -> {
            try {
                vault.sync(client, visit);
                JSONArray freshNotes = vault.notes();
                Notices.afterSync(getApplicationContext(), freshNotes);
                JSONObject freshRecap = vault.recap();
                JSONArray freshCollections = vault.collections();
                ui(() -> {
                    loadFinished();
                    if (ticket != generation) return;
                    // A rename or delete elsewhere changes only the collections, not a save.
                    boolean changed = syncState != SYNC_IDLE || differs(freshNotes, freshRecap, freshCollections);
                    recap = freshRecap;
                    notes = freshNotes;
                    collections = freshCollections;
                    collectionNames = null;
                    syncState = SYNC_IDLE;
                    announceSync = false;
                    if (changed && !query.isEmpty()) fillSaves();   // don't pull the keyboard away mid-search
                    else if (changed) render();
                    if (!changed || !query.isEmpty()) {
                        if (anyInProgress()) handler.postDelayed(poll, POLL_MS);
                    }
                });
            } catch (ReelClient.SignInRequired e) {
                ui(() -> { loadFinished(); showSignedOut(); });
            } catch (Exception e) {
                ui(() -> {
                    loadFinished();
                    if (!vault.ready()) {
                        message("Couldn't reach your vault",
                                "The server didn't answer in time. Check your connection, then try again.");
                        return;
                    }
                    // Everything on the phone still works; say quietly that it's not the latest.
                    notes = vault.notes();
                    recap = vault.recap();
                    collections = vault.collections();
                    syncState = SYNC_FAILED;
                    announceSync = false;
                    render();
                    if (internet()) {
                        // The phone is online, so the free server is asleep: catch up by itself
                        // once it's awake, here if the vault is still open, else in the background.
                        SyncJob.follow(getApplicationContext());
                        handler.removeCallbacks(catchUp);
                        handler.postDelayed(catchUp, 25_000);
                    }
                });
            }
        });
    }

    /** Redraw from the phone's vault: instant, no network. Nothing changed: nothing moves. */
    private void renderLocal() {
        Vault vault = Vault.get(this);
        if (!vault.ready()) return;
        JSONArray freshNotes = vault.notes();
        JSONObject freshRecap = vault.recap();
        JSONArray freshCollections = vault.collections();
        boolean changed = differs(freshNotes, freshRecap, freshCollections);
        notes = freshNotes;
        recap = freshRecap;
        collections = freshCollections;
        if (changed) {
            collectionNames = null;
            render();
        }
    }

    /** Redraw from the phone's vault even if no save changed (the pile's order did). */
    private void redrawNow() {
        Vault vault = Vault.get(this);
        if (!vault.ready()) return;
        notes = vault.notes();
        recap = vault.recap();
        collections = vault.collections();
        collectionNames = null;
        render();
    }

    /** True when the vault differs from what's on screen (saves, recap, or the collections strip). */
    private boolean differs(JSONArray freshNotes, JSONObject freshRecap, JSONArray freshCollections) {
        return notes == null || recap == null || collections == null
                || !freshNotes.toString().equals(notes.toString())
                || !freshRecap.toString().equals(recap.toString())
                || !freshCollections.toString().equals(collections.toString());
    }

    private void loadFinished() {
        loading = false;
        handler.removeCallbacks(tick);
    }

    // ── Loading feedback ───────────────────────────────────────────────────

    /** First open with nothing cached: the shape of the vault, breathing, plus honest progress. */
    private void showSkeleton() {
        nav(false);
        screen.clear();
        screen.add(header(), 0);

        skeletonBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        skeletonBar.setMax(1000);
        skeletonBar.setProgressTintList(ColorStateList.valueOf(Sheet.SIGNAL));
        skeletonBar.setProgressBackgroundTintList(ColorStateList.valueOf(Sheet.LINE));
        LinearLayout.LayoutParams barParams = Sheet.wide(this, 10);
        barParams.height = Sheet.px(this, 3);
        screen.column.addView(skeletonBar, barParams);

        skeletonNote = Sheet.text(this, "Opening your vault…", 13, Sheet.MUTED, Sheet.BODY);
        screen.add(skeletonNote, 10);
        skeletonTimer = Sheet.text(this, "", 10, Sheet.LINE, Sheet.MONO);
        skeletonTimer.setLetterSpacing(0.12f);
        screen.add(skeletonTimer, 4);

        LinearLayout bones = Sheet.column(this, 0);
        bones.setContentDescription("Loading your vault");
        bones.addView(Sheet.boneLines(this, 2, 28, 10, 210));
        bones.addView(spaced(skeletonStats(), 22));
        bones.addView(spaced(Sheet.bone(this, 130, 11, 3), 32));
        LinearLayout todos = Sheet.column(this, 8);
        todos.addView(Sheet.bone(this, 0, 52, 12));
        todos.addView(Sheet.bone(this, 0, 52, 12));
        bones.addView(spaced(todos, 14));
        LinearLayout tabs = new LinearLayout(this);
        for (int i = 0; i < 4; i++) {
            View tab = Sheet.bone(this, 0, 32, 8);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, Sheet.px(this, 32), 1);
            if (i > 0) params.leftMargin = Sheet.px(this, 6);
            tabs.addView(tab, params);
        }
        bones.addView(spaced(tabs, 30));
        LinearLayout rows = Sheet.column(this, 10);
        for (int i = 0; i < 4; i++) rows.addView(skeletonRow());
        bones.addView(spaced(rows, 14));
        Sheet.pulse(bones);
        screen.add(bones, 18);
        onLoadingTick();
    }

    private View spaced(View view, int topDp) {
        LinearLayout.LayoutParams params = Sheet.wide(this, topDp);
        ViewGroup.LayoutParams own = view.getLayoutParams();
        if (own != null && own.width > 0) params.width = own.width;
        if (own != null && own.height > 0) params.height = own.height;
        view.setLayoutParams(params);
        return view;
    }

    private View skeletonStats() {
        LinearLayout row = new LinearLayout(this);
        for (int i = 0; i < 3; i++) {
            LinearLayout cell = Sheet.column(this, 8);
            cell.setPadding(Sheet.px(this, 12), Sheet.px(this, 12), Sheet.px(this, 12), Sheet.px(this, 12));
            cell.setBackground(Sheet.shape(0, Sheet.px(this, 10), Sheet.px(this, 1), Sheet.LINE));
            cell.addView(Sheet.bone(this, 34, 20, 4));
            cell.addView(Sheet.bone(this, 48, 8, 3));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (i > 0) params.leftMargin = Sheet.px(this, 8);
            row.addView(cell, params);
        }
        return row;
    }

    private View skeletonRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(Sheet.px(this, 10), Sheet.px(this, 10), Sheet.px(this, 12), Sheet.px(this, 10));
        row.setBackground(Sheet.shape(Sheet.SURFACE, Sheet.px(this, 14), 0, 0));
        View cover = Sheet.bone(this, 62, 84, 6);
        row.addView(cover);
        LinearLayout words = Sheet.column(this, 9);
        words.setPadding(Sheet.px(this, 14), Sheet.px(this, 4), 0, 0);
        words.addView(Sheet.bone(this, 90, 8, 3));
        words.addView(Sheet.bone(this, 0, 14, 4));
        words.addView(Sheet.bone(this, 150, 14, 4));
        words.addView(Sheet.bone(this, 110, 9, 3));
        row.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return row;
    }

    /** Once a second while loading: move the progress on, and say why it's taking a while. */
    private void onLoadingTick() {
        if (!loading && skeletonBar == null) return;
        long seconds = Math.max(0, (System.currentTimeMillis() - loadStartedAt) / 1000);
        if (skeletonBar != null && skeletonBar.isAttachedToWindow()) {
            // Eases towards the end but never claims to be done: a cold server takes ~30-60 s.
            skeletonBar.setProgress((int) Math.min(950, 1000 * (1 - Math.exp(-seconds / 20.0))));
            skeletonNote.setText(seconds < 3 ? "Opening your vault…"
                    : seconds < 9 ? "Connecting to your vault…"
                    : seconds < 45 ? "The server is waking up. It naps when nobody's using it, so the first open "
                            + "after a quiet spell can take up to a minute."
                    : "Still waking up. Almost there…");
            skeletonTimer.setText(seconds < 3 ? "" : seconds + "S");
        } else if (syncLine != null && syncLine.isAttachedToWindow() && syncState == SYNC_LOADING) {
            syncLine.setText(syncText(seconds));
        }
        if (loading) {
            handler.removeCallbacks(tick);
            handler.postDelayed(tick, 1000);
        }
    }

    private final Runnable catchUp = () -> {
        if (visible && syncState == SYNC_FAILED && !loading) load(false, false);
    };

    /** Is the phone itself online? Then a failed sync means the server is still waking. */
    private boolean internet() {
        try {
            ConnectivityManager manager = getSystemService(ConnectivityManager.class);
            Network network = manager == null ? null : manager.getActiveNetwork();
            NetworkCapabilities caps = network == null ? null : manager.getNetworkCapabilities(network);
            return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private String syncText(long seconds) {
        if (syncState == SYNC_FAILED) {
            Vault vault = Vault.get(this);
            long at = vault.syncedAt();
            int waiting = vault.pending();
            return (internet() ? "SERVER WAKING · " : "OFFLINE · ") + (at > 0 ? "UPDATED " + age(at) : "NOT UPDATED YET")
                    + (waiting > 0 ? " · " + waiting + (waiting == 1 ? " CHANGE" : " CHANGES") + " WAITING" : "")
                    + " · TAP TO RETRY";
        }
        if (seconds < 5) return "● UPDATING…";
        return "● WAKING THE SERVER · " + seconds + "S";
    }

    private static String age(long savedAt) {
        long minutes = Math.max(0, (System.currentTimeMillis() - savedAt) / 60_000);
        if (minutes < 1) return "JUST NOW";
        if (minutes < 60) return minutes + " MIN AGO";
        long hours = minutes / 60;
        if (hours < 24) return hours + " H AGO";
        return (hours / 24) + " D AGO";
    }

    /** Under the header while the shown vault isn't fresh from the server yet; an empty slot otherwise. */
    private View syncStatus() {
        boolean show = (syncState == SYNC_LOADING && announceSync) || syncState == SYNC_FAILED;
        long seconds = Math.max(0, (System.currentTimeMillis() - loadStartedAt) / 1000);
        TextView line = Sheet.text(this, show ? syncText(seconds) : " ", 10, Sheet.MUTED, Sheet.MONO);
        line.setLetterSpacing(0.1f);
        line.setSingleLine(true);
        line.setEllipsize(TextUtils.TruncateAt.END);
        line.setPadding(0, Sheet.px(this, 4), 0, Sheet.px(this, 4));
        if (!show) {
            line.setVisibility(View.INVISIBLE);   // keeps its height
            syncLine = null;
            return line;
        }
        syncLine = line;
        if (syncState == SYNC_FAILED) {
            syncLine.setOnClickListener(v -> refresh());
        } else {
            Sheet.pulse(syncLine);
        }
        return syncLine;
    }

    // ── Vault ──────────────────────────────────────────────────────────────

    /** Free reels left / "add your key": fetched beside the vault, never in its way. */
    private void refreshAiBanner() {
        try {
            String before = KeysActivity.bannerText(KeysActivity.cached(this));
            JSONObject fresh = client.aiOverview();
            KeysActivity.remember(getApplicationContext(), fresh);
            String after = KeysActivity.bannerText(fresh);
            if (after == null ? before != null : !after.equals(before)) {
                ui(() -> { if (recap != null && notes != null) render(); });
            }
        } catch (Exception ignored) {
            // The banner is a hint; the vault works without it.
        }
    }

    /** "ReelSharing 0.7.3 is ready · Update now": one tap downloads and installs it here. */
    private View updateBanner() {
        if (!UpdateNotice.available(this)) return null;
        String name = UpdateNotice.availableName(this);
        TextView banner = Sheet.text(this, (name.isEmpty() ? "A new ReelSharing is ready" : "ReelSharing " + name + " is ready")
                + "  ·  Update now  →", 14, Sheet.TEXT, Sheet.BOLD);
        int pad = Sheet.px(this, 14);
        banner.setPadding(pad, Sheet.px(this, 12), pad, Sheet.px(this, 12));
        banner.setBackground(Sheet.shape(Sheet.SURFACE, Sheet.px(this, 12), Sheet.px(this, 1), Sheet.SIGNAL));
        banner.setOnClickListener(v -> startActivity(new Intent(this, UpdateActivity.class)
                .putExtra(UpdateActivity.EXTRA_NOW, true)));
        return banner;
    }

    private View aiBanner() {
        String text = KeysActivity.bannerText(KeysActivity.cached(this));
        if (text == null) return null;
        TextView banner = Sheet.text(this, text, 14, Sheet.TEXT, Sheet.BOLD);
        int pad = Sheet.px(this, 14);
        banner.setPadding(pad, Sheet.px(this, 12), pad, Sheet.px(this, 12));
        banner.setBackground(Sheet.shape(Sheet.SURFACE, Sheet.px(this, 12), Sheet.px(this, 1), Sheet.SIGNAL));
        banner.setOnClickListener(v -> KeysActivity.open(this));
        return banner;
    }

    /** Home, Saves or Ask; You is its own screen (Nav). */
    /** The tabs you can swipe between, in the order of the bar. */
    private static final java.util.List<String> TABS = java.util.Arrays.asList(Nav.HOME, Nav.SAVES, Nav.ASK);

    void show(String which) {
        if (Nav.YOU.equals(which)) { Nav.go(this, which); return; }
        if (notes == null || recap == null) { tab = which; return; }
        int dir = Integer.signum(TABS.indexOf(which) - TABS.indexOf(tab));
        open(which);
        screen.slideIn(dir);   // from the side the tab sits on, as if you'd swiped
    }

    /** Draw {@code which} from the top, without any motion of the page itself. */
    private void open(String which) {
        boolean changed = !which.equals(tab);
        tab = which;
        selected = null;
        screen.scroll.scrollTo(0, 0);
        render();
        if (changed && Nav.ASK.equals(which)) Motion.cascade(screen.column);   // Ask lays itself in, one piece after another
    }

    private String startTab(String asked) {
        if (Nav.HOME.equals(asked) || Nav.SAVES.equals(asked) || Nav.ASK.equals(asked)) return asked;
        String start = Look.start(this);
        return "Saves".equals(start) ? Nav.SAVES : "Ask".equals(start) ? Nav.ASK : Nav.HOME;
    }

    private void nav(boolean on) {
        navSlot.removeAllViews();
        if (on) navSlot.addView(Nav.bar(this, tab));
        navSlot.setVisibility(on ? View.VISIBLE : View.GONE);
    }

    private void render() {
        int scrollY = screen.scroll.getScrollY();
        skeletonBar = null;
        skeletonNote = null;
        skeletonTimer = null;
        if (collections == null) collections = Vault.get(this).collections();
        collectionNames = SaveRows.names(collections);
        drawnSignal = Sheet.SIGNAL;
        screen.clear();
        nav(true);
        savesBox = null;
        screen.add(header(), 0);
        // The status line always keeps its room, so the page doesn't jump when it comes and goes.
        screen.add(syncStatus(), 0);
        if (Nav.SAVES.equals(tab)) saves();
        else if (Nav.ASK.equals(tab)) ask();
        else home();
        Scrolls.keep(screen.scroll, scrollY);   // same place, before the first frame: taps land where you aim
        if (anyInProgress()) handler.postDelayed(poll, POLL_MS);
    }

    // ── Home ───────────────────────────────────────────────────────────────

    private void home() {
        View banner = updateBanner();
        if (banner == null) banner = aiBanner();
        if (banner != null) screen.add(banner, 8);
        java.util.List<Todos.Item> open = Todos.open(notes);
        JSONObject totals = recap.optJSONObject("totals");
        int unopened = totals == null ? 0 : totals.optInt("unopened", 0);
        if (notes.length() == 0) {
            screen.add(lead("Nothing saved yet.", "In Instagram, YouTube or Reddit tap Share, then ReelSharing."), 12);
            return;
        }
        screen.add(lead(open.isEmpty() ? "Nothing left to try." : open.size() + (open.size() == 1 ? " thing to try." : " things to try."),
                unopened == 0 ? "Every save opened." : (unopened == 1 ? "One save" : unopened + " saves") + " never opened."), 4);
        View pile = Gestures.keepOff(CardStack.of(this, notes, this::redrawNow));   // its cards own sideways drags
        if (pile != null) screen.add(pile, 16);
        addDue(recap.optJSONArray("due_reminders"));
        if (!open.isEmpty()) {
            screen.add(section("Next up", "All " + open.size(), v -> startActivity(new Intent(this, TodosActivity.class))), 30);
            LinearLayout list = Sheet.column(this, 8);
            java.util.Set<String> shownSaves = new java.util.HashSet<>();
            for (Todos.Item item : open) {
                if (shownSaves.size() >= 3) break;
                if (!shownSaves.add(item.noteId())) continue;   // one to-do per save, so the list isn't one save
                list.addView(TodoRows.row(this, item, this::redrawNow));
            }
            screen.add(list, 12);
        }
        screen.add(section("Collections", null, null), 30);
        // After a command: draw what it changed (already synced), then catch up as usual.
        screen.column.addView(Fans.of(this, collections, () -> {
            renderLocal();
            load(false, false);
        }), Fans.bleed(this, 10));
    }

    /** "12 things to try." in white, then a quieter second sentence. */
    private TextView lead(String loud, String quiet) {
        android.text.SpannableStringBuilder text = new android.text.SpannableStringBuilder(loud + " " + quiet);
        text.setSpan(new android.text.style.ForegroundColorSpan(Sheet.MUTED), loud.length() + 1, text.length(), 0);
        TextView lead = Sheet.text(this, text, 27, Sheet.TEXT, Sheet.HEAD_SEMI);
        lead.setLineSpacing(0, 1.0f);
        return lead;
    }

    /** A section title with an optional "All 12 ›" on the right. */
    private View section(String title, String more, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Sheet.px(this, 32));
        row.addView(Sheet.text(this, title, 25, Sheet.TEXT, Sheet.HEAD),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (more != null) {
            LinearLayout link = new LinearLayout(this);
            link.setGravity(Gravity.CENTER_VERTICAL);
            link.setPadding(Sheet.px(this, 12), Sheet.px(this, 8), 0, Sheet.px(this, 8));
            link.addView(Sheet.text(this, more, 14, Sheet.MUTED, Sheet.BODY));
            link.addView(Icons.view(this, "chevron-right", Sheet.MUTED, 17), new LinearLayout.LayoutParams(Sheet.px(this, 17), Sheet.px(this, 17)));
            link.setOnClickListener(click);
            row.addView(link);
        }
        return row;
    }

    // ── Saves ──────────────────────────────────────────────────────────────

    private void saves() {
        View search = searchBox();
        screen.add(search, 8);
        if (focusSearch) {
            focusSearch = false;
            search.requestFocus();
            search.post(() -> {
                android.view.inputmethod.InputMethodManager keys = getSystemService(android.view.inputmethod.InputMethodManager.class);
                if (keys != null) keys.showSoftInput(search, 0);
            });
        }
        screen.add(SavesGrid.tools(this, filter, this::render, f -> { filter = f; render(); }, grid), 10);
        savesBox = Sheet.column(this, 0);
        screen.add(savesBox, 0);
        fillSaves();
    }

    // ── Ask ────────────────────────────────────────────────────────────────

    private void ask() {
        // As in the mockup: the question at the top, the rest held at the bottom, near the thumb.
        TextView title = Sheet.text(this, "What do you want to find or do?", 36, Sheet.TEXT, Sheet.HEAD_SEMI);
        title.setLineSpacing(0, 1.0f);
        screen.add(title, 4);
        screen.column.addView(new View(this), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        java.util.List<ChatStore.Summary> chats = new ChatStore(this).chats();
        if (!chats.isEmpty()) {
            screen.add(section("Carry on", "All chats", v -> startActivity(new Intent(this, ChatsActivity.class))), 24);
            for (int i = 0; i < Math.min(2, chats.size()); i++) {
                ChatStore.Summary chat = chats.get(i);
                screen.add(ChatViews.past(this, chat,
                        v -> startActivity(new Intent(this, ChatActivity.class).putExtra(ChatActivity.EXTRA_CHAT, chat.id))), 0);
            }
        }
        screen.add(section("Ask something new", null, null), chats.isEmpty() ? 24 : 10);
        String[][] asks = {{"search", "Find the reel I saved about…", ""},
                {"square-check-big", "Give me three things to try tonight", "Give me three things to try tonight"}};
        for (String[] a : asks) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Sheet.px(this, 15), Sheet.px(this, 13), Sheet.px(this, 15), Sheet.px(this, 13));
            row.setBackground(Sheet.shape(Sheet.SURFACE, Sheet.px(this, 13), 0, 0));
            row.setForeground(Sheet.ripple(this, Sheet.px(this, 13)));
            row.addView(Icons.view(this, a[0], Sheet.SIGNAL, 22), new LinearLayout.LayoutParams(Sheet.px(this, 22), Sheet.px(this, 22)));
            TextView words = Sheet.text(this, a[1], 15, Sheet.TEXT, Sheet.BODY);
            words.setPadding(Sheet.px(this, 13), 0, 0, 0);
            row.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            row.setContentDescription(a[1]);
            Motion.pressRow(row);
            row.setOnClickListener(v -> startActivity(new Intent(this, ChatActivity.class)
                    .putExtra(ChatActivity.EXTRA_NEW, true)
                    .putExtra(a[2].isEmpty() ? ChatActivity.EXTRA_TYPE : ChatActivity.EXTRA_ASK,
                            a[2].isEmpty() ? "Find the reel I saved about " : a[2])));
            screen.add(row, 9);
        }
        screen.add(ChatViews.askBar(this), 17);
        if (KeysActivity.bannerText(KeysActivity.cached(this)) != null) {
            View ai = aiBanner();
            if (ai != null) screen.add(ai, 14);
        }
    }

    /** What the grid asks of this screen. */
    private final SavesGrid.Host grid = new SavesGrid.Host() {
        @Override public java.util.Set<String> selected() { return selected; }

        @Override public void startSelecting(String firstId) {
            if (selected == null) selected = new java.util.LinkedHashSet<>();
            if (firstId != null) selected.add(firstId);
            render();
        }

        @Override public void selectionChanged() { render(); }

        @Override public void changed() { redrawNow(); }
    };

    /** The header while picking saves: how many, and what to do with them. */
    private View selectionHeader() {
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setMinimumHeight(Sheet.px(this, 48));
        bar.addView(Icons.button(this, "x", "Stop selecting", v -> { selected = null; render(); }));
        TextView count = Sheet.text(this, selected.size() + " selected", 22, Sheet.TEXT, Sheet.HEAD);
        count.setPadding(Sheet.px(this, 6), 0, 0, 0);
        bar.addView(count, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (!selected.isEmpty()) {
            bar.addView(Icons.button(this, "check", "Mark done", v -> {
                for (String id : selected) Vault.get(this).setState(id, "done");
                Snack.show(this, selected.size() == 1 ? "Marked done" : selected.size() + " marked done", null);
                selected = null;
                redrawNow();
            }));
            bar.addView(Icons.button(this, "folder-plus", "Add to a collection", v ->
                    CollectionViews.pickMany(this, new java.util.ArrayList<>(selected), () -> { selected = null; redrawNow(); })));
            bar.addView(Icons.button(this, "trash-2", "Delete", v -> confirmDeleteSelected()));
        }
        return bar;
    }

    private void confirmDeleteSelected() {
        int n = selected.size();
        Dialogs.show(this, new Sheet(this).sticker("Delete", Sheet.SIGNAL)
                .title(n == 1 ? "Delete this save?" : "Delete " + n + " saves?")
                .message("They go from your vault and your memory: their to-dos, reminders and collections too.")
                .primary("Delete", () -> {
                    for (String id : selected) Vault.get(this).delete(id);
                    selected = null;
                    redrawNow();
                })
                .secondary("Cancel", () -> { })
                .create());
    }

    private View header() {
        if (Nav.SAVES.equals(tab) && selected != null) return selectionHeader();
        View extra = null;
        if (Nav.HOME.equals(tab)) extra = Icons.button(this, "search", "Search your saves", v -> { focusSearch = true; show(Nav.SAVES); });
        else if (Nav.ASK.equals(tab)) extra = Icons.button(this, "history", "Earlier chats", v -> startActivity(new Intent(this, ChatsActivity.class)));
        updateBadge = Sheet.text(this, "UPDATE", 10, Sheet.BG, Sheet.MONO);
        updateBadge.setLetterSpacing(0.12f);
        updateBadge.setPadding(Sheet.px(this, 8), Sheet.px(this, 4), Sheet.px(this, 8), Sheet.px(this, 4));
        updateBadge.setBackground(Sheet.shape(Sheet.SIGNAL, Sheet.px(this, 6), 0, 0));
        updateBadge.setOnClickListener(v -> openUpdates());
        updateBadge.setVisibility(UpdateNotice.available(this) ? View.VISIBLE : View.GONE);
        return Headers.top(this, updateBadge, extra);
    }

    private void showUpdateBadge() {
        if (updateBadge != null) {
            updateBadge.setVisibility(UpdateNotice.available(this) ? View.VISIBLE : View.GONE);
        }
        // The check finished after the vault was drawn: show the "Update now" banner.
        if (UpdateNotice.available(this) && notes != null && recap != null && !isFinishing()) render();
    }

    private void addDue(JSONArray due) {
        if (due == null || due.length() == 0) return;
        screen.add(Sheet.label(this, "Reminders due", Sheet.SIGNAL), 30);
        LinearLayout list = Sheet.column(this, 8);
        for (int i = 0; i < due.length(); i++) {
            JSONObject card = due.optJSONObject(i);
            if (card != null) list.addView(miniRow(card.optString("title", "Untitled"), "Reminder", card.optString("id")));
        }
        screen.add(list, 12);
    }


    /** Search the vault on the phone: instant, offline, every word must match. */
    private View searchBox() {
        EditText box = new EditText(this);
        box.setHint("Search your saves");
        android.graphics.drawable.Drawable glass = Icons.drawable(this, "search", Sheet.MUTED);
        glass.setBounds(0, 0, Sheet.px(this, 22), Sheet.px(this, 22));
        box.setCompoundDrawablesRelative(glass, null, null, null);
        box.setCompoundDrawablePadding(Sheet.px(this, 11));
        box.setHintTextColor(Sheet.MUTED);
        box.setTextColor(Sheet.TEXT);
        box.setTextSize(15);
        box.setSingleLine(true);
        box.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        box.setText(query);
        int pad = Sheet.px(this, 14);
        box.setPadding(pad, Sheet.px(this, 12), pad, Sheet.px(this, 12));
        box.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(this, 13), 0, 0));   // filled, no edge, as in the mockup
        box.setMinHeight(Sheet.px(this, 48));
        box.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                query = s.toString().trim();
                fillSaves();
            }
        });
        return box;
    }

    private void fillSaves() {
        if (savesBox == null) return;
        JSONArray source = query.isEmpty() ? notes : Vault.get(this).search(query);
        // Built once per draw, not on every keystroke of a search.
        if (collectionNames == null) collectionNames = SaveRows.names(Vault.get(this));
        SavesGrid.fill(this, savesBox, source, filter, query, collectionNames, grid);
    }

    /** One save: a framed cover like a film negative, then words. */
    private View miniRow(String title, String tag, String noteId) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Sheet.px(this, 14), Sheet.px(this, 12), Sheet.px(this, 14), Sheet.px(this, 12));
        row.setBackground(Sheet.shape(Sheet.RAISED, Sheet.px(this, 12), 0, 0));
        TextView label = Sheet.text(this, title, 15, Sheet.TEXT, Sheet.BOLD);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(Sheet.text(this, tag.toUpperCase(Locale.ROOT) + "  →", 10, Sheet.SIGNAL, Sheet.MONO));
        row.setOnClickListener(v -> NoteActivity.open(this, noteId));
        return row;
    }

    private boolean anyInProgress() {
        for (int i = 0; notes != null && i < notes.length(); i++) {
            JSONObject note = notes.optJSONObject(i);
            if (note != null && Labels.inProgress(note.optString("status"))) return true;
        }
        return false;
    }

    // ── Signed out / sign-in ───────────────────────────────────────────────

    private void showSignedOut() {
        showSignIn(false);
    }

    /** The film strip, the words and Google's button; {@code busy}: the account is being opened. */
    private void showSignIn(boolean busy) {
        nav(false);
        handler.removeCallbacks(poll);
        handler.removeCallbacks(tick);
        skeletonBar = null;
        syncState = SYNC_IDLE;
        screen.clear();
        View hello = SignInView.make(this, fullHeight(), busy, v -> signInWithGoogle());
        screen.add(hello, 0);
        screen.scroll.post(() -> {
            int h = fullHeight();
            if (h > 0 && hello.getLayoutParams().height != h) {
                hello.getLayoutParams().height = h;
                hello.requestLayout();
            }
        });
    }

    /** What the screen shows below the status bar: the sign-in screen fills it and doesn't scroll. */
    private int fullHeight() {
        int h = screen.scroll.getHeight() - screen.column.getPaddingTop() - screen.column.getPaddingBottom();
        return h > 0 ? h : (int) (getResources().getDisplayMetrics().heightPixels * 0.86f);
    }

    private void signInWithGoogle() {
        GoogleSignIn.start(this, client, new GoogleSignIn.Done() {
            @Override public void opening() { if (!isDestroyed()) showSignIn(true); }
            @Override public void signedIn() { if (!isDestroyed()) start(); }
            @Override public void useBrowser() { if (!isDestroyed()) startLogin(); }
            @Override public void cancelled() { }
            @Override public void failed(String why) {
                if (isDestroyed()) return;
                showSignIn(false);
                toast(why);
            }
        });
    }

    private void startLogin() {
        waitingForLogin = true;
        screen.loading("Opening Google sign-in…");
        ReelClient.IO.execute(() -> {
            try {
                Uri url = client.newLogin(null);
                ui(() -> {
                    try {
                        client.setLoginOrigin(ReelClient.ORIGIN_APP);
                        startActivity(Tabs.signIn(url));
                        showWaiting();
                    } catch (RuntimeException e) {
                        waitingForLogin = false;
                        message("Couldn't open sign-in", "Make sure a browser is installed and try again.");
                    }
                });
            } catch (Exception e) {
                ui(() -> {
                    waitingForLogin = false;
                    message("Couldn't start sign-in", "Check your connection and try again.");
                });
            }
        });
    }

    private void showWaiting() {
        nav(false);
        screen.clear();
        screen.add(Sheet.label(this, "Almost there", Sheet.SIGNAL), 0);
        screen.add(Sheet.text(this, "Finish signing in", 34, Sheet.TEXT, Sheet.HEAD), 64);
        screen.add(Sheet.text(this, "Pick your Google account and you'll land back here.",
                16, Sheet.MUTED, Sheet.BODY), 12);
        screen.add(Sheet.button(this, "Restart sign-in", true, v -> startLogin()), 32);
    }


    // ── Plumbing ───────────────────────────────────────────────────────────

    private void openUpdates() {
        startActivity(new Intent(this, UpdateActivity.class));
    }

    private void message(String title, String body) {
        nav(false);
        screen.clear();
        screen.add(Sheet.label(this, "ReelSharing", Sheet.TEXT), 0);
        screen.add(Sheet.text(this, title, 34, Sheet.TEXT, Sheet.HEAD), 64);
        screen.add(Sheet.text(this, body, 16, Sheet.MUTED, Sheet.BODY), 12);
        screen.add(Sheet.button(this, "Try again", true, v -> start()), 32);
    }

    private void ui(Runnable op) {
        runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) op.run(); });
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacks(catchUp);
        handler.removeCallbacks(poll);
        handler.removeCallbacks(tick);
        Dialogs.closeAll(this);
        super.onDestroy();
    }
}
