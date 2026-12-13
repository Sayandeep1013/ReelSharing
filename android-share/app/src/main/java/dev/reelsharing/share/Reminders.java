package dev.reelsharing.share;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Set;

/**
 * "Remind me about this": a notification at the time set on a save. One alarm, for whichever
 * reminder is next. Alarms don't survive a reboot or an update, and reminders also change through
 * sync, so {@link #arm} simply works it out again each time.
 */
public final class Reminders extends BroadcastReceiver {
    static final String CHANNEL = "reminders";
    private static final String PREFS = "reminders";
    private static final String SHOWN = "shown";   // "note id|time": each reminder notifies once
    private static final int ALARM = 0x52530200;
    /** A reminder this late (the phone was off) is still worth a notification; older ones wait in the app. */
    private static final long LATE_MS = 24 * 3600_000L;

    @Override public void onReceive(Context context, Intent intent) {
        // The alarm itself, or the phone has started, or its clock was changed.
        PendingResult result = goAsync();
        ReelClient.FETCH.execute(() -> {
            try {
                SyncJob.keepFresh(context);   // arms the alarm as well
            } finally {
                result.finish();
            }
        });
    }

    /** Show what's due and set the alarm for the next one. */
    static synchronized void arm(Context context) {
        long now = System.currentTimeMillis();
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Set<String> shown = prefs.getStringSet(SHOWN, new HashSet<>());
        Set<String> keep = new HashSet<>();
        JSONArray saves = Vault.get(context).reminders();
        long next = Long.MAX_VALUE;
        for (int i = 0; i < saves.length(); i++) {
            JSONObject note = saves.optJSONObject(i);
            long at = note == null ? -1 : Times.parse(note.optString("remind_at"));
            if (at < 0 || !waiting(note)) continue;
            String key = note.optString("id") + "|" + at;
            if (at > now) {
                next = Math.min(next, at);
            } else if (shown.contains(key)) {
                keep.add(key);
            } else if (now - at < LATE_MS) {
                if (notify(context, note)) keep.add(key);
            }
        }
        // Removed, moved or finished since: its notification has nothing left to say.
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        Set<String> still = new HashSet<>();
        for (String key : keep) still.add(key.substring(0, key.indexOf('|')));
        for (String key : shown) {
            String id = key.substring(0, key.indexOf('|'));
            if (manager != null && !still.contains(id)) manager.cancel("reminder", id.hashCode());
        }
        if (!keep.equals(shown)) prefs.edit().putStringSet(SHOWN, keep).apply();

        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        if (alarms == null) return;
        PendingIntent ring = PendingIntent.getBroadcast(context, ALARM, new Intent(context, Reminders.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        if (next == Long.MAX_VALUE) {
            alarms.cancel(ring);
        } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, ring);
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, ring);   // turned off in Android 12's settings: up to an hour late
        }
    }

    /** Finished and archived saves don't remind any more (the same rule as the home screen's "Reminders due"). */
    private static boolean waiting(JSONObject note) {
        String state = note.optString("user_state");
        return "done".equals(note.optString("status")) && !"done".equals(state) && !"archived".equals(state);
    }

    @SuppressWarnings("deprecation")
    private static boolean notify(Context context, JSONObject note) {
        if (!Look.notifyReminders(context)) return true;   // switched off in Settings: Home still lists it as due
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return false;
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Reminders",
                    NotificationManager.IMPORTANCE_HIGH));
            builder = new Notification.Builder(context, CHANNEL);
        } else {
            builder = new Notification.Builder(context).setPriority(Notification.PRIORITY_HIGH)
                    .setDefaults(Notification.DEFAULT_ALL);
        }
        String id = note.optString("id");
        int number = id.hashCode();
        PendingIntent tap = PendingIntent.getActivity(context, number,
                NoteActivity.intent(context, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        int open = Labels.openActions(note);
        String words = open > 0 ? open + (open == 1 ? " to-do waiting" : " to-dos waiting") : "You asked to be reminded about this save.";
        builder.setSmallIcon(R.drawable.ic_stat_saved).setColor(Sheet.SIGNAL)
                .setContentTitle(Labels.title(note)).setContentText(words)
                .setContentIntent(tap).setAutoCancel(true);
        try {
            manager.notify("reminder", number, builder.build());
            return true;
        } catch (SecurityException e) {
            return true;   // notifications are off: the home screen still lists it as due
        }
    }

    /** Sign-out: another account must not get this one's reminders. */
    static void clear(Context context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply();
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager != null) manager.cancelAll();
        arm(context);
    }
}
