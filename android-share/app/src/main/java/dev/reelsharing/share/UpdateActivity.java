package dev.reelsharing.share;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.widget.TextView;
import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class UpdateActivity extends Activity {
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private ReleaseUpdates.Candidate candidate;
    private boolean awaitingPermission;
    private boolean running;
    private AlertDialog dialog;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        check();
    }

    private void check() {
        if (BuildConfig.DEBUG) {
            show("Debug build", "In-app updates work after the first release-signed installation. "
                    + "This debug build uses a different signature.");
            return;
        }
        candidate = null;
        progress("Checking GitHub for updates…");
        IO.execute(() -> {
            try {
                ReleaseUpdates.Candidate result = ReleaseUpdates.check(BuildConfig.VERSION_CODE);
                ui(() -> {
                    running = false;
                    candidate = result;
                    if (result == null) {
                        show("No newer stable Android release", "You're on version " + BuildConfig.VERSION_NAME + ".");
                        return;
                    }
                    display(new AlertDialog.Builder(this)
                            .setTitle("ReelSharing " + result.tag.version + " is available")
                            .setMessage("Download the signed update from ReelSharing's GitHub release. "
                                    + "Android will ask before installing it.")
                            .setPositiveButton("Download and install", (d, w) -> requestInstall())
                            .setNegativeButton("Not now", (d, w) -> finish()));
                });
            } catch (Exception error) {
                ui(() -> retry("Couldn't check for updates", reason(error), this::check));
            }
        });
    }

    private void requestInstall() {
        if (running || candidate == null) return;
        if (!ReleasePolicy.fresh(candidate.checkedAt, SystemClock.elapsedRealtime())) {
            retry("Update check expired", "Check again before downloading.", this::check);
            return;
        }
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            display(new AlertDialog.Builder(this)
                    .setTitle("Allow ReelSharing to install its update")
                    .setMessage("Android requires one-time permission for this app. "
                            + "Even after granting it, you still approve the installation.")
                    .setPositiveButton("Open Android settings", (d, w) -> grantInstallPermission())
                    .setNegativeButton("Not now", (d, w) -> finish()));
            return;
        }
        download(candidate);
    }

    private void grantInstallPermission() {
        try {
            Intent settings = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName()));
            awaitingPermission = true;
            startActivityForResult(settings, 701);
        } catch (ActivityNotFoundException | SecurityException e) {
            awaitingPermission = false;
            show("Install permission unavailable", "Android settings didn't allow ReelSharing to request installation.");
        }
    }

    @Override @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != 701 || !awaitingPermission) return;
        awaitingPermission = false;
        if (Build.VERSION.SDK_INT >= 26 && getPackageManager().canRequestPackageInstalls()) {
            requestInstall();
        } else {
            retry("Install permission not granted", "Nothing was installed.", this::requestInstall);
        }
    }

    private void download(ReleaseUpdates.Candidate update) {
        progress("Downloading and verifying the signed update…");
        IO.execute(() -> {
            File apk = null;
            try {
                apk = ReleaseUpdates.download(getApplicationContext(), update);
                if (isFinishing() || isDestroyed()) return;
                if (!ReleasePolicy.fresh(update.checkedAt, SystemClock.elapsedRealtime())) {
                    throw new ReleaseUpdates.UpdateError("That update check expired. Check for updates again.");
                }
                UpdateInstaller.prepare(getApplicationContext(), apk, update.tag.code);
                ui(() -> show("Update sent to Android", "Approve the installation in Android's confirmation dialog."));
            } catch (Exception error) {
                ui(() -> retry("Update wasn't installed", error.getMessage(), this::check));
            } finally {
                if (apk != null) apk.delete();
            }
        });
    }

    private static String reason(Exception error) {
        return error instanceof ReleaseUpdates.UpdateError ? error.getMessage() : null;
    }

    private void progress(String label) {
        running = true;
        TextView view = new TextView(this);
        int padding = (int) (24 * getResources().getDisplayMetrics().density);
        view.setPadding(padding, padding, padding, padding);
        view.setText(label);
        display(new AlertDialog.Builder(this).setView(view).setCancelable(false));
    }

    private void show(String title, String message) {
        running = false;
        display(new AlertDialog.Builder(this).setTitle(title).setMessage(message)
                .setPositiveButton("Close", (d, w) -> finish()));
    }

    private void retry(String title, String message, Runnable action) {
        running = false;
        display(new AlertDialog.Builder(this).setTitle(title)
                .setMessage(message == null ? "Check your connection and try again." : message)
                .setPositiveButton("Try again", (d, w) -> action.run())
                .setNegativeButton("Close", (d, w) -> finish()));
    }

    private void display(AlertDialog.Builder builder) {
        if (dialog != null) dialog.dismiss();
        dialog = builder.create();
        dialog.setOnCancelListener(d -> finish());
        dialog.show();
    }

    private void ui(Runnable task) {
        runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) task.run(); });
    }

    @Override protected void onDestroy() {
        if (dialog != null) dialog.dismiss();
        super.onDestroy();
    }
}
