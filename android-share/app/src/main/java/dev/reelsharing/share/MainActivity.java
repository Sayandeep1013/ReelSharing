package dev.reelsharing.share;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    // Serialize session refresh and writes even when multiple Android tasks
    // launch this share target.
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private ReelClient client;
    private AlertDialog dialog;
    private String sharedLink;
    private boolean busy;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setFinishOnTouchOutside(false);
        client = new ReelClient(getApplicationContext());
        if (state != null) sharedLink = state.getString("sharedLink");
        if (state != null && state.getBoolean("busy")) {
            // A recreated UI cannot know if the prior POST was accepted.
            showEnd("Check your ReelSharing vault",
                    "A request may have reached the server. Check before sharing again.");
            return;
        }
        handle(getIntent());
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("sharedLink", sharedLink);
        state.putBoolean("busy", busy);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (busy) {
            toast("ReelSharing is busy. Try sharing again in a moment.");
            return;
        }
        setIntent(intent);
        handle(intent);
    }

    private void handle(Intent intent) {
        if (!ReelClient.configured()) {
            showEnd("ReelSharing isn't configured",
                    "This build needs the ReelSharing API and Supabase project settings.");
            return;
        }
        if (Intent.ACTION_VIEW.equals(intent.getAction())) {
            completeLogin(intent.getData());
            return;
        }
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            sharedLink = extract(intent);
            if (sharedLink == null) {
                showEnd("No supported link found",
                        "Share a video link from Instagram, YouTube, Reddit, or another supported site.");
                return;
            }
            showShare();
            return;
        }
        sharedLink = null;
        showAccount();
    }

    private String extract(Intent intent) {
        try {
            List<CharSequence> parts = new ArrayList<>();
            parts.add(intent.getCharSequenceExtra(Intent.EXTRA_TEXT));
            ClipData clip = intent.getClipData();
            if (clip != null) {
                for (int i = 0; i < Math.min(clip.getItemCount(), 8); i++) {
                    ClipData.Item item = clip.getItemAt(i);
                    parts.add(item.getText());
                    Uri uri = item.getUri();
                    if (uri != null) parts.add(uri.toString());
                }
            }
            parts.add(intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT));
            return ShareLinks.extract(parts.toArray(new CharSequence[0]));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void showShare() {
        final String link = sharedLink;
        final String host = Uri.parse(link).getHost();
        if (!client.hasSession()) {
            display(new AlertDialog.Builder(this)
                    .setTitle("Sign in to save links")
                    .setMessage("Use the same Google account as your ReelSharing vault.")
                    .setPositiveButton("Sign in with Google", (d, w) -> startLogin())
                    .setNegativeButton("Cancel", (d, w) -> finish()));
            return;
        }
        display(new AlertDialog.Builder(this)
                .setTitle("Save to ReelSharing?")
                .setMessage("Add this link from " + host + " to your video vault.")
                .setPositiveButton("Save", (d, w) -> submit(link))
                .setNegativeButton("Cancel", (d, w) -> finish()));
    }

    private void showAccount() {
        AlertDialog.Builder pane = new AlertDialog.Builder(this)
                .setTitle("ReelSharing")
                .setMessage(client.hasSession()
                        ? "Ready. Share a link from another app and choose ReelSharing."
                        : "Sign in once, then share video links to ReelSharing from other apps.")
                .setNegativeButton("Close", (d, w) -> finish());
        if (client.hasSession()) {
            pane.setNeutralButton("Sign out on this device", (d, w) -> {
                progress("Signing out…");
                IO.execute(() -> {
                    client.signOut();
                    ui(() -> { busy = false; showAccount(); });
                });
            });
        } else {
            pane.setPositiveButton("Sign in with Google", (d, w) -> startLogin());
        }
        display(pane);
    }

    private void startLogin() {
        progress("Opening Google sign-in…");
        IO.execute(() -> {
            try {
                Uri url = client.newLogin();
                ui(() -> {
                    busy = false;
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, url)
                                .addCategory(Intent.CATEGORY_BROWSABLE));
                        display(new AlertDialog.Builder(this)
                                .setTitle("Waiting for Google sign-in…")
                                .setMessage("Finish signing in in your browser.")
                                .setNegativeButton("Close", (d, w) -> finish()));
                    } catch (RuntimeException e) {
                        showEnd("Couldn't open sign-in", "Make sure a browser is installed and try again.");
                    }
                });
            } catch (Exception e) {
                ui(() -> showEnd("Couldn't start sign-in", "Close ReelSharing and try again."));
            }
        });
    }

    private void completeLogin(Uri uri) {
        progress("Finishing sign-in…");
        IO.execute(() -> {
            try {
                client.completeLogin(uri);
                ui(() -> {
                    busy = false;
                    if (sharedLink != null) showShare();
                    else showAccount();
                });
            } catch (Exception e) {
                ui(() -> showEnd("Couldn't sign in",
                        "Try signing in again using your ReelSharing Google account."));
            }
        });
    }

    private void submit(String url) {
        progress("Adding link to ReelSharing…");
        IO.execute(() -> {
            try {
                client.queue(url);
                ui(() -> { toast("Queued in ReelSharing"); finish(); });
            } catch (ReelClient.SignInRequired e) {
                ui(() -> { busy = false; showShare(); });
            } catch (Exception e) {
                ui(() -> showEnd("Couldn't confirm the save",
                        "Check the ReelSharing vault before sharing again. If it's missing, check your connection and try again."));
            }
        });
    }

    private void progress(String message) {
        busy = true;
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.HORIZONTAL);
        content.setGravity(Gravity.CENTER_VERTICAL);
        int inset = (int) (24 * getResources().getDisplayMetrics().density);
        content.setPadding(inset, inset, inset, inset);
        content.addView(new ProgressBar(this));
        TextView label = new TextView(this);
        label.setPadding(inset, 0, 0, 0);
        label.setText(message);
        content.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        display(new AlertDialog.Builder(this).setView(content).setCancelable(false));
    }

    private void showEnd(String title, String message) {
        busy = false;
        display(new AlertDialog.Builder(this).setTitle(title).setMessage(message)
                .setPositiveButton("Close", (d, w) -> finish()));
    }

    private void display(AlertDialog.Builder builder) {
        if (dialog != null) dialog.dismiss();
        dialog = builder.create();
        dialog.setOnCancelListener(d -> finish());
        dialog.show();
    }

    private void ui(Runnable op) {
        runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) op.run(); });
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    @Override protected void onDestroy() {
        if (dialog != null) dialog.dismiss();
        super.onDestroy();
    }
}
