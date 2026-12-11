package dev.reelsharing.share;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** A quiet, advisory launcher check; install always requires a fresh user-initiated check. */
final class UpdateNotice {
    private static final String ATTEMPTED = "lastAttempt";
    private static final String FOUND_AT = "foundAt";
    private static final String VERSION = "version";
    private static final String NAME = "name";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("publicUpdateNotice", Context.MODE_PRIVATE);
    }

    static boolean available(Context context) {
        if (BuildConfig.DEBUG) return false;
        SharedPreferences data = prefs(context);
        return ReleasePolicy.hasFreshNotice(data.getInt(VERSION, 0), BuildConfig.VERSION_CODE,
                data.getLong(FOUND_AT, 0), System.currentTimeMillis());
    }

    static synchronized void maybeCheck(Context app, Runnable completed) {
        if (BuildConfig.DEBUG) return;
        SharedPreferences data = prefs(app);
        long now = System.currentTimeMillis();
        if (!ReleasePolicy.shouldAutoCheck(data.getLong(ATTEMPTED, 0), now)) return;
        data.edit().putLong(ATTEMPTED, now).apply();
        IO.execute(() -> {
            try {
                ReleaseUpdates.Candidate found = ReleaseUpdates.check(BuildConfig.VERSION_CODE);
                SharedPreferences.Editor save = data.edit();
                if (found == null) save.remove(VERSION).remove(NAME).remove(FOUND_AT);
                else save.putInt(VERSION, found.tag.code).putString(NAME, found.tag.version)
                        .putLong(FOUND_AT, System.currentTimeMillis());
                save.apply();
                completed.run();
            } catch (Exception ignored) {
                // The launcher stays usable offline and never interrupts a share.
            }
        });
    }

    /** "0.7.3", or "" when the check didn't record a name. */
    static String availableName(Context context) {
        return available(context) ? prefs(context).getString(NAME, "") : "";
    }

    private UpdateNotice() {}
}
