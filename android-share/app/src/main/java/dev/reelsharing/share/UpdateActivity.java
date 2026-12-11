package dev.reelsharing.share;

import android.app.Activity;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class UpdateActivity extends Activity {
    /** Opened from the vault's "Update now": install as soon as the check confirms it. */
    static final String EXTRA_NOW = "dev.reelsharing.share.update_now";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private ReleaseUpdates.Candidate candidate;
    private boolean awaitingPermission;
    private boolean running;
    private Dialog dialog;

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
                        show("You're up to date", "You have the newest version, " + BuildConfig.VERSION_NAME + ".");
                        return;
                    }
                    if (getIntent().getBooleanExtra(EXTRA_NOW, false)) {
                        requestInstall();
                        return;
                    }
                    display(new Sheet(this).sticker("Fresh drop", Sheet.SIGNAL)
                            .title("ReelSharing " + result.tag.version + " is here")
                            .message("It downloads and installs right here. ReelSharing closes for a moment and "
                                    + "opens again on the new version. Your saves stay as they are.")
                            .primary("Download and install", this::requestInstall)
                            .secondary("Not now", this::finish));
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
            display(new Sheet(this).sticker("One-time permission", Sheet.SIGNAL)
                    .title("Let ReelSharing install its update")
                    .message("Android requires one-time permission for this app. "
                            + "Even after granting it, you still approve the installation.")
                    .primary("Open Android settings", this::grantInstallPermission)
                    .secondary("Not now", this::finish));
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
        progress("Downloading " + update.tag.version + "…");
        IO.execute(() -> {
            File apk = null;
            try {
                apk = ReleaseUpdates.download(getApplicationContext(), update);
                if (isFinishing() || isDestroyed()) return;
                if (!ReleasePolicy.fresh(update.checkedAt, SystemClock.elapsedRealtime())) {
                    throw new ReleaseUpdates.UpdateError("That update check expired. Check for updates again.");
                }
                UpdateInstaller.prepare(getApplicationContext(), apk, update.tag.code);
                ui(() -> progress("Installing " + update.tag.version + "… ReelSharing reopens by itself."));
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
        display(new Sheet(this).view(Sheet.spinner(this, label)).cancelable(false));
    }

    private void show(String title, String message) {
        running = false;
        display(new Sheet(this).sticker("Updates", Sheet.SIGNAL).title(title).message(message)
                .primary("Close", this::finish));
    }

    private void retry(String title, String message, Runnable action) {
        running = false;
        display(new Sheet(this).sticker("Updates", Sheet.SIGNAL).title(title)
                .message(message == null ? "Check your connection and try again." : message)
                .primary("Try again", action)
                .secondary("Close", this::finish));
    }

    private void display(Sheet sheet) {
        if (dialog != null) dialog.dismiss();
        dialog = sheet.create();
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
