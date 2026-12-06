package dev.reelsharing.share;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.TextView;

public final class AuthCallbackActivity extends Activity {
    private AlertDialog progress;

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
        TextView message = new TextView(this);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        message.setPadding(pad, pad, pad, pad);
        message.setText("Finishing Google sign-in…");
        progress = new AlertDialog.Builder(this).setView(message).setCancelable(false).show();
        ReelClient client = new ReelClient(getApplicationContext());
        ReelClient.IO.execute(() -> {
            try {
                client.completeLogin(data);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    Intent open = new Intent(this, MainActivity.class)
                            .setAction(MainActivity.AUTH_RETURNED)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                    startActivity(open);
                    finish();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    progress.dismiss();
                    progress = new AlertDialog.Builder(this)
                            .setTitle("Sign-in didn’t finish")
                            .setMessage("Open ReelSharing and try signing in again. No link was submitted.")
                            .setPositiveButton("Close", (dialog, button) -> finish())
                            .setOnCancelListener(dialog -> finish()).show();
                });
            }
        });
    }

    @Override protected void onDestroy() {
        if (progress != null) progress.dismiss();
        super.onDestroy();
    }
}
