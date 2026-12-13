package dev.reelsharing.share;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Calendar;
import java.util.HashSet;
import java.util.Set;

/**
 * Two quiet notifications, each with a switch in Settings: a save is summarised and ready,
 * and the Sunday pick (one save you never opened, once a week). Both are worked out on the phone after a sync.
 */
final class Notices {
    private static final String PREFS = "notices", WAITING = "waiting", SUNDAY = "sunday_week";
    private static final String CHANNEL_READY = "ready", CHANNEL_PICK = "pick";

    private Notices() {}

    /** After a sync: saves that were being summarised and now are done. Says so unless the app is open. */
    static synchronized void afterSync(Context context, JSONArray notes) {
        // Saves shared from this phone have their own notification, moved on step by step.
        Set<String> followed = SaveNotices.afterSync(context, notes);
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Set<String> before = prefs.getStringSet(WAITING, new HashSet<>());
        Set<String> now = new HashSet<>();
        int ready = 0;
        JSONObject last = null;
        for (int i = 0; notes != null && i < notes.length(); i++) {
            JSONObject note = notes.optJSONObject(i);
            if (note == null) continue;
            String id = note.optString("id");
            if (followed.contains(id)) continue;
            String status = note.optString("status");
            if (Labels.inProgress(status)) now.add(id);
            else if ("done".equals(status) && before.contains(id)) {
                ready++;
                last = note;
            }
        }
        prefs.edit().putStringSet(WAITING, now).apply();
        if (ready == 0 || MainActivity.visible || !Look.notifyReady(context)) return;
        String title = ready == 1 ? "Ready: " + Labels.title(last) : ready + " saves are ready";
        int open = ready == 1 ? Labels.openActions(last) : 0;
        String text = ready == 1 ? (open > 0 ? "Summary and " + open + (open == 1 ? " to-do" : " to-dos") + " waiting" : "The summary is waiting")
                : "Summaries and to-dos are waiting";
        Intent tap = ready == 1 ? NoteActivity.intent(context, last.optString("id")) : new Intent(context, MainActivity.class);
        post(context, CHANNEL_READY, "Saves ready", "ready", 1, title, text, tap);
    }

    /** Sunday, once a week, between 10:00 and 20:00: the oldest save you never opened. */
    static synchronized void sunday(Context context, JSONArray notes) {
        if (!Look.sundayPick(context)) return;
        Calendar cal = Calendar.getInstance();
        int hour = cal.get(Calendar.HOUR_OF_DAY);
        if (cal.get(Calendar.DAY_OF_WEEK) != Calendar.SUNDAY || hour < 10 || hour >= 20) return;
        String week = cal.get(Calendar.YEAR) + "-" + cal.get(Calendar.WEEK_OF_YEAR);
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (week.equals(prefs.getString(SUNDAY, ""))) return;
        JSONObject pick = forgotten(notes);
        if (pick == null) return;
        prefs.edit().putString(SUNDAY, week).apply();
        post(context, CHANNEL_PICK, "Sunday pick", "pick", 2, "Sunday pick: " + Labels.title(pick),
                "You saved this and never opened it.", NoteActivity.intent(context, pick.optString("id")));
    }

    /** The oldest ready save that was never opened (notes come newest first). */
    static JSONObject forgotten(JSONArray notes) {
        for (int i = notes == null ? -1 : notes.length() - 1; i >= 0; i--) {
            JSONObject note = notes.optJSONObject(i);
            if (note != null && Recap.isOpen(note) && "new".equals(note.optString("user_state", "new"))
                    && note.optInt("open_count") == 0) return note;
        }
        return null;
    }

    @SuppressWarnings("deprecation")
    private static void post(Context context, String channel, String channelName, String tag, int number,
                             String title, String text, Intent tap) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(new NotificationChannel(channel, channelName, NotificationManager.IMPORTANCE_DEFAULT));
            builder = new Notification.Builder(context, channel);
        } else {
            builder = new Notification.Builder(context);
        }
        PendingIntent open = PendingIntent.getActivity(context, tag.hashCode(), tap.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        builder.setSmallIcon(R.drawable.ic_stat_saved).setColor(Sheet.SIGNAL)
                .setContentTitle(title).setContentText(text).setContentIntent(open).setAutoCancel(true);
        try {
            manager.notify(tag, number, builder.build());
        } catch (SecurityException ignored) {
            // Notifications are off.
        }
    }
}
