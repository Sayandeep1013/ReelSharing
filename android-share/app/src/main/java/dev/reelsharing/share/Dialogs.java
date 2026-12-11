package dev.reelsharing.share;

import android.app.Activity;
import android.app.Dialog;

import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;

/**
 * Sheets shown over a screen are closed with it, so none outlives its window: no
 * "leaked window" when a sync finishes the screen under an open sheet, and no crash
 * from dismissing a sheet whose screen has already gone.
 */
final class Dialogs {
    private static final WeakHashMap<Activity, List<Dialog>> OPEN = new WeakHashMap<>();

    private Dialogs() {}

    /** Show {@code dialog} over {@code activity}, unless the screen is already closing. */
    static Dialog show(Activity activity, Dialog dialog) {
        if (activity.isFinishing() || activity.isDestroyed()) return dialog;
        List<Dialog> open = OPEN.get(activity);
        if (open == null) {
            open = new ArrayList<>();
            OPEN.put(activity, open);
        }
        for (int i = open.size() - 1; i >= 0; i--) {
            if (!open.get(i).isShowing()) open.remove(i);
        }
        open.add(dialog);
        dialog.show();
        return dialog;
    }

    /** Dismiss when it's still up; harmless after its screen has gone. */
    static void dismiss(Dialog dialog) {
        if (dialog == null || !dialog.isShowing()) return;
        try {
            dialog.dismiss();
        } catch (IllegalArgumentException ignored) {
            // Its window went with the activity.
        }
    }

    /** From onDestroy: close everything still showing over this screen. */
    static void closeAll(Activity activity) {
        List<Dialog> open = OPEN.remove(activity);
        if (open == null) return;
        for (Dialog dialog : open) dismiss(dialog);
    }
}
