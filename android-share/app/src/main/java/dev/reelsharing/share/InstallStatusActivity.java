package dev.reelsharing.share;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.os.Bundle;

public final class InstallStatusActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        process(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        process(intent);
    }

    @SuppressWarnings("deprecation")
    private void process(Intent intent) {
        int expected = intent.getIntExtra(UpdateInstaller.EXPECTED_SESSION, -1);
        if (!UpdateInstaller.ACTION.equals(intent.getAction()) || expected == -1
                || expected != intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)) {
            finish();
            return;
        }
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirmation = Build.VERSION.SDK_INT >= 33
                    ? intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class)
                    : intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirmation != null) {
                try {
                    startActivity(confirmation);
                    finish();
                    return;
                } catch (RuntimeException ignored) { }
            }
            show("Android couldn't open the installation prompt.");
        } else if (status == PackageInstaller.STATUS_SUCCESS) {
            // This runs in the new version: open the vault again where the user was.
            try {
                startActivity(new Intent(this, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
            } catch (RuntimeException ignored) {
                // UpdatedReceiver's notification brings the user back instead.
            }
            finish();
        } else if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
            show("Installation cancelled. Your installed version was not changed.");
        } else {
            show("Android didn't install the update. Your installed version was not changed.");
        }
    }

    private void show(String text) {
        Dialog dialog = new Sheet(this).sticker("Updates", Sheet.SIGNAL).title("ReelSharing update").message(text)
                .primary("Close", this::finish).create();
        dialog.setOnCancelListener(d -> finish());
        dialog.show();
    }
}
