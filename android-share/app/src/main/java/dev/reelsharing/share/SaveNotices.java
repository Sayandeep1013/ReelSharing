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
 * One notification per shared link, moved on quietly in the shade: "Got it" the moment you
 * share, then each step the server is on, then "Ready" with the save's cover. So you can pull
 * the shade down after a long reel and see that it arrived, without opening the app.
 *
 * <p>The steps are silent (their own low channel, no sound, no pop-up over the app you're
 * watching). Only "Ready" can make a sound, under the "Saves ready" switch in Settings.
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

    /** Right at the share, before the server has heard of it. */
    static void gotIt(Context context, String url) {
        post(context, url, "Got it · " + ShareLinks.describe(url), "Sending it to your vault…", SPINNING, null,
                NoteActivity.intent(context, Vault.localId(url)), CHANNEL, false);
    }

    /** The server took it as {@code noteId}: follow it from here. */
    static synchronized void track(Context context, String url, String noteId, String text) {
        JSONObject tracked = tracked(context);
        try {
            tracked.put(noteId, url);
        } catch (JSONException ignored) {
            // Plain strings only.
        }
        save(context, tracked);
        post(context, url, "Saved · " + ShareLinks.describe(url), text, SPINNING, null,
                NoteActivity.intent(context, noteId), CHANNEL, false);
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
            Bitmap cover = Images.now(context, Labels.cover(note), COVER_PX);
            Intent tap = NoteActivity.intent(context, id);
            if (Labels.inProgress(status)) {
                String title = hasTitle(note) ? Labels.title(note) : "Saving · " + ShareLinks.describe(url);
                String text = note.optString("status_message", "");
                if (text.isEmpty() || "null".equals(text)) text = "Working on it…";
                post(context, url, title, text, step(status), cover, tap, CHANNEL, false);
                continue;
            }
            finished.add(id);
            if ("done".equals(status)) {
                int open = Labels.openActions(note);
                String text = open > 0 ? "Summary and " + open + (open == 1 ? " to-do" : " to-dos") + " waiting"
                        : "The summary is waiting";
                boolean ring = Look.notifyReady(context) && !MainActivity.visible;
                post(context, url, "Ready: " + Labels.title(note), text, NO_BAR, cover, tap,
                        ring ? CHANNEL_READY : CHANNEL, ring);
            } else {
                String why = note.optString("error_message", "");
                post(context, url, Labels.title(note),
                        why.isEmpty() || "null".equals(why) ? "Open it to try again." : why,
                        NO_BAR, cover, tap, CHANNEL, false);
            }
        }
        for (String id : finished) tracked.remove(id);
        save(context, tracked);
        return handled;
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
    private static void post(Context context, String url, String title, String text, int step, Bitmap cover,
                             Intent tap, String channel, boolean ring) {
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
            builder = new Notification.Builder(context, channel);
        } else {
            builder = new Notification.Builder(context)
                    .setPriority(ring ? Notification.PRIORITY_DEFAULT : Notification.PRIORITY_LOW);
        }
        // Same request code as the notification: each save's tap opens that save.
        PendingIntent open = PendingIntent.getActivity(context, SaveJob.idFor(url),
                tap.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        builder.setSmallIcon(R.drawable.ic_stat_saved)
                .setColor(Sheet.SIGNAL)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setOnlyAlertOnce(!ring)
                .setShowWhen(true);
        if (step == SPINNING) builder.setProgress(0, 0, true);
        else if (step >= 0) builder.setProgress(STEPS.length, step, false);
        if (step != NO_BAR) builder.setCategory(Notification.CATEGORY_PROGRESS);
        if (cover != null) builder.setLargeIcon(cover);
        try {
            manager.notify(SaveJob.idFor(url), builder.build());
        } catch (SecurityException ignored) {
            // Notifications are off: the row in the vault still shows it arrived.
        }
    }
}
