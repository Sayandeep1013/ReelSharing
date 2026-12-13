package dev.reelsharing.share;

import android.app.Application;
import android.content.Context;
import android.graphics.Typeface;

/** Runs before any screen, the share popup included: the headline font and the user's colour. Takes a few milliseconds. */
public final class ReelApp extends Application {
    @Override public void onCreate() {
        super.onCreate();
        prepare(this);
    }

    static void prepare(Context context) {
        try {
            Sheet.HEAD = Typeface.createFromAsset(context.getAssets(), "fonts/sofia-sans-extra-condensed-700.ttf");
            Sheet.HEAD_SEMI = Typeface.createFromAsset(context.getAssets(), "fonts/sofia-sans-extra-condensed-600.ttf");
        } catch (RuntimeException e) {
            android.util.Log.w("ReelSharing", "Headline font missing, using the phone's", e);
        }
        Sheet.SIGNAL = Look.colour(context);
    }
}
