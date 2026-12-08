package dev.reelsharing.share;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

public final class AuthCallbackActivity extends Activity {
    private Dialog progress;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Intent intent = getIntent();
        Uri data = intent.getData();
        if (!Intent.ACTION_VIEW.equals(intent.getAction())
                || !AuthReturn.isCallback(data == null ? null : data.toString())
                || !ReelClient.configured()) {
            finish();
            return;
        }
        progress = new Sheet(this).view(Sheet.spinner(this, "Finishing Google sign-in…")).cancelable(false).create();
        progress.show();
        ReelClient client = new ReelClient(getApplicationContext());
        ReelClient.IO.execute(() -> {
            try {
                client.completeLogin(data);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    // Back to the screen that started sign-in. No NEW_TASK: stay in the task
                    // that holds the sign-in tab, so CLEAR_TOP pops that tab (and this
                    // activity) off on the way back.
                    Class<?> origin = ReelClient.ORIGIN_APP.equals(client.loginOrigin())
                            ? MainActivity.class : ShareActivity.class;
                    Intent open = new Intent(this, origin)
                            .setAction(ShareActivity.AUTH_RETURNED)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                    startActivity(open);
                    finish();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    progress.dismiss();
                    progress = new Sheet(this).sticker("Oops", Sheet.SIGNAL)
                            .title("Sign-in didn’t finish")
                            .message("Open ReelSharing and try signing in again. No link was submitted.")
                            .primary("Close", this::finish).create();
                    progress.setOnCancelListener(dialog -> finish());
                    progress.show();
                });
            }
        });
    }

    @Override protected void onDestroy() {
        if (progress != null) progress.dismiss();
        super.onDestroy();
    }
}
