package dev.reelsharing.share;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Keeps the vault on the phone current without anyone opening the app
 * (docs/local-first-sync.md):
 *
 *   NOW       a change was made on the phone: upload it as soon as there is a network
 *   FOLLOW    a reel was just shared: check back every minute or so until the server has
 *             finished it, so it is already summarised the next time you look
 *   PERIODIC  every few hours, and after a reboot: pull whatever changed
 */
public final class SyncJob extends JobService {
    private static final String TAG = "ReelSharing";
    static final int NOW = 0x52530001;
    static final int FOLLOW = 0x52530002;
    static final int PERIODIC = 0x52530003;
    private static final long FOLLOW_EVERY_MS = 60_000;
    private static final long FOLLOW_FAST_MS = 30_000;          // the first minutes: the notification keeps up
    private static final long FOLLOW_FAST_FOR_MS = 10 * 60_000;
    private static final long FOLLOW_FOR_MS = 45 * 60_000;      // a stuck job is swept after 20 min server-side
    private static final long PERIODIC_MS = 3 * 60 * 60_000L;
    private static final String FOLLOW_SINCE = "follow_since";

    static boolean reserved(int id) {
        return id == NOW || id == FOLLOW || id == PERIODIC;
    }

    /** Upload waiting changes now (or when a network appears). */
    static void schedule(Context context) {
        run(context, new JobInfo.Builder(NOW, component(context))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY));
    }

    /** A link was queued: watch it until it's processed. */
    static void follow(Context context) {
        context.getSharedPreferences("sync", MODE_PRIVATE).edit()
                .putLong(FOLLOW_SINCE, System.currentTimeMillis()).apply();
        followLater(context, 20_000);
    }

    private static void followLater(Context context, long delayMs) {
        run(context, new JobInfo.Builder(FOLLOW, component(context))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setMinimumLatency(delayMs)
                .setOverrideDeadline(delayMs + 5 * 60_000));
    }

    /** Every few hours, surviving reboots. Safe to call on every app open. */
    static void keepFresh(Context context) {
        Reminders.arm(context);   // a reboot, an update or a force-stop cancels alarms too
        JobScheduler jobs = context.getSystemService(JobScheduler.class);
        if (jobs == null) return;
        // A force-stop cancels every job; changes still waiting go up as soon as there's a network.
        if (Vault.get(context).pending() > 0) schedule(context);
        for (JobInfo pending : jobs.getAllPendingJobs()) {
            if (pending.getId() == PERIODIC) return;
        }
        JobInfo.Builder job = new JobInfo.Builder(PERIODIC, component(context))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(PERIODIC_MS)
                .setPersisted(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) job.setRequiresBatteryNotLow(true);
        run(context, job);
    }

    static void cancelAll(Context context) {
        JobScheduler jobs = context.getSystemService(JobScheduler.class);
        if (jobs == null) return;
        jobs.cancel(NOW);
        jobs.cancel(FOLLOW);
        jobs.cancel(PERIODIC);
    }

    private static ComponentName component(Context context) {
        return new ComponentName(context, SyncJob.class);
    }

    private static void run(Context context, JobInfo.Builder job) {
        JobScheduler jobs = context.getSystemService(JobScheduler.class);
        if (jobs == null) return;
        try {
            jobs.schedule(job.build());
        } catch (RuntimeException e) {
            Log.e(TAG, "Couldn't schedule a sync", e);
        }
    }

    @Override public boolean onStartJob(JobParameters params) {
        final Context app = getApplicationContext();
        final int id = params.getJobId();
        ReelClient.FETCH.execute(() -> {
            boolean again = false;
            boolean followAgain = false;
            long followDelay = FOLLOW_EVERY_MS;
            try {
                ReelClient client = new ReelClient(app);
                if (!client.hasSession()) return;
                Vault vault = Vault.get(app);
                vault.sync(client, false);
                Notices.afterSync(app, vault.notes());
                if (id == PERIODIC) {
                    try {
                        ChatSync.run(app, client);
                    } catch (Exception e) {
                        Log.w(TAG, "Chats not synced: " + e.getMessage());
                    }
                    Chat.prepare(app);
                    Notices.sunday(app, vault.notes());
                }
                if (id == FOLLOW) {
                    long since = app.getSharedPreferences("sync", MODE_PRIVATE).getLong(FOLLOW_SINCE, 0);
                    long followed = System.currentTimeMillis() - since;
                    followAgain = anyProcessing(vault.notes()) && followed < FOLLOW_FOR_MS;
                    if (followed < FOLLOW_FAST_FOR_MS) followDelay = FOLLOW_FAST_MS;
                }
            } catch (ReelClient.SignInRequired e) {
                // Nothing to sync for a signed-out phone.
            } catch (Exception e) {
                Log.w(TAG, "Sync job " + Integer.toHexString(id) + " failed: " + e.getMessage());
                again = id != PERIODIC;   // periodic simply runs again at its next slot
            } finally {
                jobFinished(params, again);
                // Only after finishing: scheduling this job's id while it runs would cancel it.
                if (followAgain) followLater(app, followDelay);
            }
        });
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        return params.getJobId() != PERIODIC;   // ops are idempotent: safe to run again
    }

    static boolean anyProcessing(JSONArray notes) {
        for (int i = 0; notes != null && i < notes.length(); i++) {
            JSONObject note = notes.optJSONObject(i);
            if (note != null && Labels.inProgress(note.optString("status"))) return true;
        }
        return false;
    }
}
