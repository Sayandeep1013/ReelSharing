package dev.reelsharing.share;

import android.app.PendingIntent;
import android.app.ActivityOptions;
import android.os.Bundle;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;

final class UpdateInstaller {
    static final String ACTION = "dev.reelsharing.share.UPDATE_INSTALL_STATUS";
    static final String EXPECTED_SESSION = "dev.reelsharing.share.expected_session";

    static void prepare(Context context, File apk, int expectedVersion) throws Exception {
        if (expectedVersion <= BuildConfig.VERSION_CODE) throw new IllegalArgumentException("Update is not newer.");
        PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(ReleasePolicy.PACKAGE);
        params.setSize(apk.length());
        // An app updating itself may skip Android's "Update?" dialog (API 31+, and
        // UPDATE_PACKAGES_WITHOUT_USER_ACTION on 33+). Where Android still wants the user,
        // InstallStatusActivity opens its prompt, as before.
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        int id = installer.createSession(params);
        boolean committed = false;
        try (PackageInstaller.Session session = installer.openSession(id)) {
            try (InputStream in = new FileInputStream(apk);
                 OutputStream out = session.openWrite("base.apk", 0, apk.length())) {
                byte[] buffer = new byte[16384];
                for (int n; (n = in.read(buffer)) != -1; ) out.write(buffer, 0, n);
                session.fsync(out);
            }
            Intent status = new Intent(context, InstallStatusActivity.class)
                    .setAction(ACTION).putExtra(EXPECTED_SESSION, id)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
            // Android 15 requires the creator to opt in. The mutable callback is
            // explicit, private, scoped to this session and sent only to PackageInstaller.
            Bundle launch = null;
            if (Build.VERSION.SDK_INT >= 35) {
                launch = ActivityOptions.makeBasic().setPendingIntentCreatorBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle();
            }
            PendingIntent callback = PendingIntent.getActivity(context, id, status, flags, launch);
            session.commit(callback.getIntentSender());
            committed = true;
        } finally {
            if (!committed) installer.abandonSession(id);
        }
    }

    private UpdateInstaller() {}
}
