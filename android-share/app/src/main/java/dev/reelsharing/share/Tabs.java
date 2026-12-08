package dev.reelsharing.share;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

/** Opening web pages: sign-in as a Custom Tab, everything else in the browser. */
final class Tabs {
    private Tabs() {}

    /**
     * Google sign-in as a Custom Tab (the browser's in-app layer) rather than a full
     * browser tab. It lives in the task of the screen that started sign-in, so when
     * sign-in returns that screen is brought back with CLEAR_TOP and the tab is popped
     * off. Browsers without Custom Tabs ignore the extras and open the page normally.
     */
    static Intent signIn(Uri url) {
        Intent tab = new Intent(Intent.ACTION_VIEW, url).addCategory(Intent.CATEGORY_BROWSABLE);
        Bundle session = new Bundle();
        session.putBinder("android.support.customtabs.extra.SESSION", null);
        tab.putExtras(session);
        tab.putExtra("android.support.customtabs.extra.TOOLBAR_COLOR", Sheet.BG);
        tab.putExtra("android.support.customtabs.extra.TITLE_VISIBILITY", 1);
        return tab;
    }

    /** Open a page (the original reel, the web vault) in the browser or its app. */
    static void open(Activity activity, String url) {
        if (url == null || url.isEmpty()) return;
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (RuntimeException e) {
            Toast.makeText(activity, "No app found to open that link.", Toast.LENGTH_SHORT).show();
        }
    }
}
