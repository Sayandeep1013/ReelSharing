package dev.reelsharing.share;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/**
 * One notification per shared link, moved on quietly in the shade. Within seconds of the share
 * it shows the reel itself (caption, author, picture: {@link LinkPreview}), so a glance at the
 * shade says "got this one". The server's steps follow underneath as a status line and bar,
 * ending in "Ready" with the save's own title and cover.
 *
 * <p>Steps are silent (their own low channel: no sound, no pop-up over the app you're watching).
 * Only "Ready" can make a sound, under the "Saves ready" switch in Settings.
 */
final class SaveNotices {
    private static final String CHANNEL = "saving", CHANNEL_READY = "ready";
    private static final String PREFS = "save_notices", TRACKED = "tracked";   // {note id: shared link}
    // The server's steps in order (backend/services/processor.py).
    private static final String[] STEPS = {"pending", "downloading", "extracting", "transcribing", "analyzing",
            "embedding", "summarizing", "researching"};
    private static final int NO_BAR = -2, SPINNING = -1;
    private static final int COVER_PX = 256;

    private SaveNotices() {}

    /** One notification, as the shade shows it. */
    private static final class Card {
        String title, status, caption = "", author = "", cover = "";
        int step = SPINNING;
        Intent tap;
        String channel = CHANNEL;
        boolean ring;
    }

    /** Right at the share, before anything is known. */
    static void gotIt(Context context, String url) {
        Card c = new Card();
        c.title = "Got it · " + ShareLinks.describe(url);
        c.status = "Saving to your vault…";
        c.tap = NoteActivity.intent(context, Vault.localId(url));
        show(context, url, c, null);
    }

    /** The phone found the caption and picture: the notification shows the reel itself. */
    static synchronized void preview(Context context, String url, LinkPreview.Preview p) {
        String noteId = idFor(tracked(context), url);
        Card c = new Card();
        c.title = "Got it · " + ShareLinks.describe(url);
        c.status = noteId == null ? "Saving to your vault…" : "In your vault · summarising it now";
        c.tap = NoteActivity.intent(context, noteId == null ? Vault.localId(url) : noteId);
        show(context, url, c, p);
    }

    /** The server took it as {@code noteId}: follow it from here. */
    static synchronized void track(Context context, String url, String noteId, String status) {
        JSONObject tracked = tracked(context);
        try {
            tracked.put(noteId, url);
        } catch (JSONException ignored) {
            // Plain strings only.
        }
        save(context, tracked);
        Card c = new Card();
        c.title = "Got it · " + ShareLinks.describe(url);
        c.status = status;
        c.tap = NoteActivity.intent(context, noteId);
        show(context, url, c, Vault.get(context).preview(url));
    }

    /** SaveJob says something else about this save (needs a key): stop following it. */
    static synchronized void untrack(Context context, String noteId) {
        JSONObject tracked = tracked(context);
        tracked.remove(noteId);
        save(context, tracked);
    }

    /**
     * After a sync: move each followed save's notification on. Returns the ids it spoke for,
     * so {@link Notices} doesn't announce the same save a second time.
     */
    static synchronized Set<String> afterSync(Context context, JSONArray notes) {
        Set<String> handled = new HashSet<>();
        JSONObject tracked = tracked(context);
        if (tracked.length() == 0) return handled;
        Map<String, JSONObject> byId = new HashMap<>();
        for (int i = 0; notes != null && i < notes.length(); i++) {
            JSONObject note = notes.optJSONObject(i);
            if (note != null) byId.put(note.optString("id"), note);
        }
        Iterator<String> ids = tracked.keys();
        Set<String> finished = new HashSet<>();
        while (ids.hasNext()) {
            String id = ids.next();
            String url = tracked.optString(id);
            JSONObject note = byId.get(id);
            handled.add(id);
            if (note == null) {   // deleted meanwhile
                cancel(context, url);
                finished.add(id);
                continue;
            }
            String status = note.optString("status");
            Card c = new Card();
            c.tap = NoteActivity.intent(context, id);
            c.title = hasTitle(note) ? Labels.title(note) : "Got it · " + ShareLinks.describe(url);
            String cover = Labels.cover(note);
            c.cover = cover == null ? "" : cover;
            if (Labels.inProgress(status)) {
                String message = note.optString("status_message", "");
                c.status = message.isEmpty() || "null".equals(message) ? "Working on it…" : message;
                c.step = step(status);
            } else {
                finished.add(id);
                c.step = NO_BAR;
                if ("done".equals(status)) {
                    int open = Labels.openActions(note);
                    c.title = "Ready: " + Labels.title(note);
                    c.status = open > 0 ? "Summary and " + open + (open == 1 ? " to-do" : " to-dos") + " waiting"
                            : "The summary is waiting";
                    c.caption = note.optString("summary", "");
                    c.ring = Look.notifyReady(context) && !MainActivity.visible;
                    c.channel = c.ring ? CHANNEL_READY : CHANNEL;
                } else {
                    String why = note.optString("error_message", "");
                    c.title = Labels.title(note);
                    c.status = why.isEmpty() || "null".equals(why) ? "Open it to try again." : why;
                }
            }
            LinkPreview.Preview p = "done".equals(status) ? null : Vault.get(context).preview(url);
            show(context, url, c, p);
        }
        for (String id : finished) tracked.remove(id);
        save(context, tracked);
        return handled;
    }

    /** Fill what the server doesn't know yet from the phone's preview, then post. */
    private static void show(Context context, String url, Card c, LinkPreview.Preview p) {
        if (p != null) {
            if (c.title.startsWith("Got it · ") && !p.title.isEmpty()) c.title = p.title;
            if (c.caption.isEmpty()) c.caption = p.caption;
            if (c.author.isEmpty()) c.author = p.author;
            if (c.cover.isEmpty()) c.cover = p.image;
        }
        Bitmap picture = c.cover.isEmpty() ? null : Images.now(context, c.cover, COVER_PX);
        post(context, url, c, picture);
    }

    private static String idFor(JSONObject tracked, String url) {
        Iterator<String> ids = tracked.keys();
        while (ids.hasNext()) {
            String id = ids.next();
            if (url.equals(tracked.optString(id))) return id;
        }
        return null;
    }

    private static boolean hasTitle(JSONObject note) {
        String title = note.optString("title", "").trim();
        return !title.isEmpty() && !"null".equals(title) && !title.startsWith("Processing");
    }

    private static int step(String status) {
        for (int i = 0; i < STEPS.length; i++) {
            if (STEPS[i].equals(status)) return i == 0 ? SPINNING : i;
        }
        return SPINNING;
    }

    private static JSONObject tracked(Context context) {
        try {
            return new JSONObject(prefs(context).getString(TRACKED, "{}"));
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    private static void save(Context context, JSONObject tracked) {
        prefs(context).edit().putString(TRACKED, tracked.toString()).apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static void cancel(Context context, String url) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager != null) manager.cancel(SaveJob.idFor(url));
    }

    @SuppressWarnings("deprecation")
    private static void post(Context context, String url, Card c, Bitmap picture) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel saving = new NotificationChannel(CHANNEL, "Saving now", NotificationManager.IMPORTANCE_LOW);
            saving.setDescription("A reel you just shared, from \"Got it\" to ready. Silent.");
            saving.setShowBadge(false);
            manager.createNotificationChannel(saving);
            manager.createNotificationChannel(new NotificationChannel(CHANNEL_READY, "Saves ready",
                    NotificationManager.IMPORTANCE_DEFAULT));
            builder = new Notification.Builder(context, c.channel);
        } else {
            builder = new Notification.Builder(context)
                    .setPriority(c.ring ? Notification.PRIORITY_DEFAULT : Notification.PRIORITY_LOW);
        }
        // Same request code as the notification: each save's tap opens that save.
        PendingIntent open = PendingIntent.getActivity(context, SaveJob.idFor(url),
                c.tap.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String expanded = c.caption.isEmpty() ? c.status : c.status + "\n\n" + c.caption;
        builder.setSmallIcon(R.drawable.ic_stat_saved)
                .setColor(Sheet.SIGNAL)
                .setContentTitle(c.title)
                .setContentText(c.status)
                .setStyle(new Notification.BigTextStyle().bigText(expanded))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setOnlyAlertOnce(!c.ring)
                .setShowWhen(true);
        if (!c.author.isEmpty()) builder.setSubText(c.author);
        if (c.step == SPINNING) builder.setProgress(0, 0, true);
        else if (c.step >= 0) builder.setProgress(STEPS.length, c.step, false);
        if (c.step != NO_BAR) builder.setCategory(Notification.CATEGORY_PROGRESS);
        if (picture != null) builder.setLargeIcon(picture);
        try {
            manager.notify(SaveJob.idFor(url), builder.build());
        } catch (SecurityException ignored) {
            // Notifications are off: the row in the vault still shows it arrived.
        }
    }
}
