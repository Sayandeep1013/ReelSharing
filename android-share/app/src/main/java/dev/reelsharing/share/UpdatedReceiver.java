package dev.reelsharing.share;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * Runs once in the new version after ReelSharing replaced itself. InstallStatusActivity
 * normally reopens the app; if Android blocks that background start, this notification
 * brings the user back with one tap. MainActivity clears it and says "Updated to X".
 */
public final class UpdatedReceiver extends BroadcastReceiver {
    static final String PREFS = "selfUpdate";
    static final String UPDATED_TO = "updatedTo";
    static final int NOTIFICATION = 0x52530100;
    private static final String CHANNEL = "updates";

    @Override public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) return;
        SyncJob.keepFresh(context);   // an update cancels scheduled jobs; put them back
        if (MainActivity.visible) {   // the vault already reopened: a short note is enough
            android.widget.Toast.makeText(context, "Updated to " + BuildConfig.VERSION_NAME,
                    android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(UPDATED_TO, BuildConfig.VERSION_NAME).apply();
        notifyUpdated(context);
    }

    @SuppressWarnings("deprecation")
    private static void notifyUpdated(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Updates",
                    NotificationManager.IMPORTANCE_DEFAULT));
            builder = new Notification.Builder(context, CHANNEL);
        } else {
            builder = new Notification.Builder(context);
        }
        Intent open = new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent tap = PendingIntent.getActivity(context, NOTIFICATION, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        builder.setSmallIcon(R.drawable.ic_stat_saved)
                .setColor(0xFFFF5A1F)
                .setContentTitle("ReelSharing updated to " + BuildConfig.VERSION_NAME)
                .setContentText("Tap to open your vault.")
                .setContentIntent(tap)
                .setAutoCancel(true);
        try {
            manager.notify(NOTIFICATION, builder.build());
        } catch (SecurityException ignored) {
            // Notifications are off: the app says "Updated" the next time it opens.
        }
    }

    /** MainActivity: say it once, and clear the notification. */
    static String takeUpdatedTo(Context context) {
        String to = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(UPDATED_TO, null);
        if (to == null) return null;
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(UPDATED_TO).apply();
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager != null) manager.cancel(NOTIFICATION);
        return to;
    }
}
