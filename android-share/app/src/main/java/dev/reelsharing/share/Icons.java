package dev.reelsharing.share;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;

/** Line icons (Lucide, ISC licence) as vector drawables named ic_<name>, tinted in code. */
final class Icons {
    private Icons() {}

    static Drawable drawable(Context context, String name, int color) {
        int id = context.getResources().getIdentifier("ic_" + name.replace('-', '_'), "drawable", context.getPackageName());
        if (id == 0) throw new IllegalArgumentException("No icon " + name);
        Drawable icon = context.getDrawable(id).mutate();
        icon.setTint(color);
        return icon;
    }

    static ImageView view(Context context, String name, int color, int sizeDp) {
        ImageView image = new ImageView(context);
        image.setImageDrawable(drawable(context, name, color));
        image.setImageTintList(ColorStateList.valueOf(color));
        int size = Sheet.px(context, sizeDp);
        image.setLayoutParams(new FrameLayout.LayoutParams(size, size, Gravity.CENTER));
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return image;
    }

    /** A 44 dp round-cornered button holding one icon. */
    static FrameLayout button(Context context, String name, String description, View.OnClickListener click) {
        FrameLayout box = new FrameLayout(context);
        box.addView(view(context, name, Sheet.TEXT, 22));
        box.setContentDescription(description);
        box.setMinimumWidth(Sheet.px(context, 44));
        box.setMinimumHeight(Sheet.px(context, 44));
        box.setBackground(Sheet.ripple(context, Sheet.px(context, 12)));
        box.setClickable(true);
        if (click != null) box.setOnClickListener(click);
        return Motion.press(box, 0.86f);
    }
}
