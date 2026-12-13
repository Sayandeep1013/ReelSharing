package dev.reelsharing.share;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.PersistableBundle;
import android.util.Log;

import org.json.JSONObject;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Sends a shared link to the vault after the share popup has already closed, so the
 * user goes straight back to scrolling. The outcome arrives as a notification.
 *
 * <p>A JobScheduler job (not a bare thread) because the share popup finishes at once:
 * the job keeps the process alive through a slow, cold-starting API, and waits for a
 * network if the phone is offline.
 */
public final class SaveJob extends JobService {
    private static final String TAG = "ReelSharing";
    private static final String URL = "url";
    private static final String CHANNEL = "saves";
    private static final int WAITING = 0, SENT = 1, STOPPED = 2;
    // jobId -> the state of its current run. One service instance runs every job.
    private final ConcurrentHashMap<Integer, AtomicInteger> runs = new ConcurrentHashMap<>();
    private static final java.util.concurrent.ExecutorService PREVIEW = java.util.concurrent.Executors.newFixedThreadPool(2);

    enum Queued { STARTED, ALREADY_SAVING, FAILED }

    /** Queue a background save of this link. Safe to call from the share popup's UI thread. */
    static Queued enqueue(Context context, String url) {
        JobScheduler jobs = context.getSystemService(JobScheduler.class);
        if (jobs == null) return Queued.FAILED;
        int id = idFor(url);
        // Same link shared twice in a row: never send it twice. (Rescheduling a running
        // job id would stop it mid-request and post the link again.)
        for (JobInfo pending : jobs.getAllPendingJobs()) {
            if (pending.getId() == id) return Queued.ALREADY_SAVING;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Run now rather than whenever the scheduler batches background work.
            try {
                if (jobs.schedule(job(context, id, url).setExpedited(true).build()) == JobScheduler.RESULT_SUCCESS) {
                    return Queued.STARTED;
                }
            } catch (RuntimeException e) {
                // Out of expedited quota: fall through to a regular job.
                Log.w(TAG, "Expedited save job refused, trying a regular one", e);
            }
        }
        try {
            return jobs.schedule(job(context, id, url).build()) == JobScheduler.RESULT_SUCCESS
                    ? Queued.STARTED : Queued.FAILED;
        } catch (RuntimeException e) {
            // Logged: this was silent when Android 14+ refused jobs without ACCESS_NETWORK_STATE.
            Log.e(TAG, "Couldn't schedule the save job", e);
            return Queued.FAILED;
        }
    }

    /** Stop a save that hasn't started yet (its row was deleted on the phone). */
    static void cancel(Context context, String url) {
        JobScheduler jobs = context.getSystemService(JobScheduler.class);
        if (jobs != null) jobs.cancel(idFor(url));
    }

    private static JobInfo.Builder job(Context context, int id, String url) {
        PersistableBundle extras = new PersistableBundle();
        extras.putString(URL, url);
        return new JobInfo.Builder(id, new ComponentName(context, SaveJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setExtras(extras);
    }

    static int idFor(String url) {
        int id = url.hashCode();
        return SyncJob.reserved(id) ? id + 16 : id;   // never collide with the sync jobs
    }

    @Override public boolean onStartJob(JobParameters params) {
        final String url = params.getExtras().getString(URL);
        if (url == null) return false;
        final Context app = getApplicationContext();
        final int id = params.getJobId();
        final AtomicInteger run = new AtomicInteger(WAITING);
        runs.put(id, run);
        // The caption and picture, straight from the phone in a few seconds, while the server
        // (maybe asleep) takes its time. Best effort: the save doesn't depend on it.
        final java.util.concurrent.CountDownLatch previewed = new java.util.concurrent.CountDownLatch(1);
        PREVIEW.execute(() -> {
            try {
                LinkPreview.Preview preview = LinkPreview.fetch(url);
                if (preview != null) {
                    Vault.get(app).previewShared(url, preview);
                    SaveNotices.preview(app, url, preview);
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "No preview for the shared link", e);
            } finally {
                previewed.countDown();
            }
        });
        ReelClient.IO.execute(() -> {
            // Stopped while waiting for the IO thread: the rescheduled run sends it instead.
            if (!run.compareAndSet(WAITING, SENT)) return;
            try {
                JSONObject receipt = new ReelClient(app).queue(url);
                String noteId = receipt.optString("note_id");
                Vault.get(app).adoptShared(url, noteId);
                SyncJob.follow(app);   // bring the summary onto the phone once the server is done
                JSONObject ai = receipt.optJSONObject("ai");
                String mode = ai == null ? "" : ai.optString("mode");
                if ("none".equals(mode)) {
                    SaveNotices.untrack(app, noteId);
                    notify(app, url, "Saved. Add your AI key to summarise it",
                            "Your free reels are used up. Add your own free Groq key, then tap Retry on the save.",
                            keys(app));
                } else if ("free".equals(mode)) {
                    int left = ai.optInt("free_left");
                    SaveNotices.track(app, url, noteId, "In your vault · summarising it now (" + left
                            + (left == 1 ? " free reel" : " free reels") + " left)");
                } else {
                    SaveNotices.track(app, url, noteId, "In your vault · summarising it now");
                }
            } catch (ReelClient.SignInRequired e) {
                Vault.get(app).dropShared(url);
                notify(app, url, "Sign in to save this",
                        "Your ReelSharing sign-in expired. Tap to sign in and save it.", reshare(app, url));
            } catch (Exception e) {
                // The server may or may not have taken it: don't send it again blindly. If it
                // did, the next sync swaps the phone's row for the server's.
                Vault.get(app).failShared(url, "The server didn't confirm it. If it doesn't turn up after the next sync, tap Retry.");
                SyncJob.follow(app);
                notify(app, url, "Couldn't confirm the save",
                        "Check your vault. If it isn't there, share it to ReelSharing again.", vault(app));
            } finally {
                runs.remove(id, run);
                // A warm server answers in a second: give the preview a moment before the job ends.
                try {
                    previewed.await(15, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                jobFinished(params, false);
            }
        });
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        // Retry only if the request never went out; a half-sent save must not be repeated.
        AtomicInteger run = runs.get(params.getJobId());
        return run != null && run.compareAndSet(WAITING, STOPPED);
    }

    // ── Notifications ──────────────────────────────────────────────────────

    static PendingIntent vault(Context context) {
        Intent open = new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(context, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private static PendingIntent keys(Context context) {
        Intent open = new Intent(context, KeysActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(context, 1, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private static PendingIntent reshare(Context context, String url) {
        Intent share = new Intent(context, ShareActivity.class)
                .setAction(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, url)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(context, idFor(url), share,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    @SuppressWarnings("deprecation")
    private static void notify(Context context, String url, String title, String text, PendingIntent tap) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Saves",
                    NotificationManager.IMPORTANCE_DEFAULT));
            builder = new Notification.Builder(context, CHANNEL);
        } else {
            builder = new Notification.Builder(context);
        }
        builder.setSmallIcon(R.drawable.ic_stat_saved)
                .setColor(0xFFFF5A1F)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(tap)
                .setAutoCancel(true);
        try {
            manager.notify(idFor(url), builder.build());
        } catch (SecurityException ignored) {
            // Notifications turned off: the save itself still happened.
        }
    }
}
