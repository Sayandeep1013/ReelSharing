package dev.reelsharing.share;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

import java.util.List;

/** The memory graph: a circle per topic, sized by how much is behind it, joined where saves are shared. */
@SuppressLint("ViewConstructor")
final class TopicMap extends View {
    interface Picked {
        void on(String topic);
    }

    private final List<Interests.Topic> topics;
    private final List<Interests.Link> links;
    private final Picked picked;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint words = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final String[] names;
    private final android.graphics.Bitmap[] covers;   // the newest save's cover, shown inside each circle
    private final android.graphics.Path clip = new android.graphics.Path();
    private final android.graphics.Matrix fit = new android.graphics.Matrix();
    private final float[] circle;     // what is drawn
    private final float[] room;       // what it needs, with its name underneath
    private float[][] at;
    private int laidOutFor;
    private int down = -1;
    // Dragging: a topic follows the finger, the ones joined to it are pulled along, the rest make room.
    private float[][] home;
    private float[][] speed;
    private int held = -1;
    private float downX, downY;
    private boolean moved;
    private boolean running;
    private final Runnable step = this::step;

    TopicMap(Context context, List<Interests.Topic> all, Picked picked) {
        super(context);
        this.topics = Interests.strongest(all);
        this.links = Interests.links(topics);
        this.picked = picked;
        words.setTypeface(Sheet.BOLD);
        words.setTextSize(12 * getResources().getDisplayMetrics().scaledDensity);
        words.setTextAlign(Paint.Align.CENTER);
        int n = topics.size();
        names = new String[n];
        covers = new android.graphics.Bitmap[n];
        circle = new float[n];
        room = new float[n];
        double top = n == 0 ? 1 : Math.max(0.0001, topics.get(0).points);
        for (int i = 0; i < n; i++) {
            names[i] = CollectionViews.shorten(topics.get(i).name, 16);
            circle[i] = dp(9) + dp(25) * (float) Math.sqrt(topics.get(i).points / top);
            room[i] = Math.max(circle[i] + dp(22), words.measureText(names[i]) / 2 + dp(3));
        }
        for (int i = 0; i < n; i++) {
            final int k = i;
            for (org.json.JSONObject note : topics.get(i).saves) {
                String url = Labels.cover(note);
                if (url == null) continue;
                Images.bitmap(context, url, Math.round(circle[i] * 2), b -> { covers[k] = b; invalidate(); });
                break;
            }
        }
        setContentDescription("Map of your topics. The list shows the same ones.");
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        float area = 0;
        for (float r : room) area += 4 * r * r;
        float height = Math.max(width * 0.8f, area * 1.35f / Math.max(1, width));
        if (laidOutFor != width && width > 0) {
            for (int i = 0; i < room.length; i++) room[i] = Math.min(room[i], width / 2f);
            at = Interests.layout(room, links, width, height, dp(2));
            home = new float[at.length][];
            speed = new float[at.length][2];
            for (int i = 0; i < at.length; i++) home[i] = at[i].clone();
            laidOutFor = width;
        }
        setMeasuredDimension(width, Math.round(height));
    }

    @Override protected void onDraw(Canvas canvas) {
        if (at == null) return;
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(0xFF5A564C);
        for (Interests.Link link : links) {
            paint.setStrokeWidth(dp(1.5f));
            canvas.drawLine(at[link.from][0], at[link.from][1], at[link.to][0], at[link.to][1], paint);
        }
        for (int i = 0; i < circle.length; i++) {
            float x = at[i][0];
            float y = at[i][1];
            boolean loud = i == 0 && topics.get(i).score == 100;   // orange stays rare: only the strongest
            float r = circle[i];
            // As in the mockup: a cover from the topic inside the circle, a dark edge, the top topic ringed in orange.
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(i == down ? Sheet.LINE : Sheet.RAISED);
            canvas.drawCircle(x, y, r, paint);
            android.graphics.Bitmap cover = covers[i];
            if (cover != null) {
                canvas.save();
                clip.reset();
                clip.addCircle(x, y, r, android.graphics.Path.Direction.CW);
                canvas.clipPath(clip);
                float scale = Math.max(2 * r / cover.getWidth(), 2 * r / cover.getHeight());
                fit.reset();
                fit.postScale(scale, scale);
                fit.postTranslate(x - cover.getWidth() * scale / 2, y - cover.getHeight() * scale / 2);
                canvas.drawBitmap(cover, fit, paint);
                if (i == down) canvas.drawColor(0x33000000);
                canvas.restore();
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(loud ? 4 : 2));
            paint.setColor(loud ? Sheet.SIGNAL : Sheet.BG);
            canvas.drawCircle(x, y, r, paint);
            words.setColor(topics.get(i).score >= 0 ? Sheet.TEXT : Sheet.MUTED);
            canvas.drawText(names[i], x, y + r + dp(17), words);
        }
    }

    @SuppressLint("ClickableViewAccessibility")   // the list next to it does the same by button
    @Override public boolean onTouchEvent(MotionEvent event) {
        float x = event.getX(), y = event.getY();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                down = hit(x, y);
                if (down < 0) return false;
                held = down;
                downX = x;
                downY = y;
                moved = false;
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (held < 0) return false;
                if (!moved && Math.hypot(x - downX, y - downY) > dp(8)) {
                    moved = true;
                    getParent().requestDisallowInterceptTouchEvent(true);   // the page stays still while a topic moves
                }
                if (moved) {
                    at[held][0] = clamp(x, circle[held], getWidth() - circle[held]);
                    at[held][1] = clamp(y, circle[held], getHeight() - circle[held] - dp(16));
                    run();
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (held >= 0 && !moved && hit(x, y) == held) picked.on(topics.get(held).name);
                held = -1;
                down = -1;
                run();
                invalidate();
                return true;
            case MotionEvent.ACTION_CANCEL:
                held = -1;
                down = -1;
                run();
                invalidate();
                return true;
            default:
                return true;
        }
    }

    private void run() {
        if (running || at == null) return;
        running = true;
        postOnAnimation(step);
    }

    /** One frame of springs: home, the links, and no overlaps. Stops once everything is still. */
    private void step() {
        float energy = 0;
        int n = at.length;
        for (int i = 0; i < n; i++) {
            if (i == held) { speed[i][0] = speed[i][1] = 0; continue; }
            float fx = (home[i][0] - at[i][0]) * 0.05f, fy = (home[i][1] - at[i][1]) * 0.05f;
            for (Interests.Link link : links) {
                int o = link.from == i ? link.to : link.to == i ? link.from : -1;
                if (o < 0) continue;
                fx += ((at[o][0] - home[o][0]) - (at[i][0] - home[i][0])) * 0.07f;
                fy += ((at[o][1] - home[o][1]) - (at[i][1] - home[i][1])) * 0.07f;
            }
            for (int j = 0; j < n; j++) {
                if (j == i) continue;
                float dx = at[i][0] - at[j][0], dy = at[i][1] - at[j][1];
                float d = Math.max(0.01f, (float) Math.hypot(dx, dy)), min = circle[i] + circle[j] + dp(6);
                if (d < min) {
                    fx += dx / d * (min - d) * 0.2f;
                    fy += dy / d * (min - d) * 0.2f;
                }
            }
            speed[i][0] = (speed[i][0] + fx) * 0.84f;
            speed[i][1] = (speed[i][1] + fy) * 0.84f;
            at[i][0] = clamp(at[i][0] + speed[i][0], circle[i], getWidth() - circle[i]);
            at[i][1] = clamp(at[i][1] + speed[i][1], circle[i], getHeight() - circle[i] - dp(16));
            energy += Math.abs(speed[i][0]) + Math.abs(speed[i][1]);
        }
        invalidate();
        if (held >= 0 || energy > 0.05f) {
            postOnAnimation(step);
        } else {
            running = false;
        }
    }

    private static float clamp(float v, float lo, float hi) {
        return hi < lo ? (lo + hi) / 2 : Math.max(lo, Math.min(hi, v));
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(step);
        running = false;
        super.onDetachedFromWindow();
    }

    private int hit(float x, float y) {
        int best = -1;
        double nearest = Double.MAX_VALUE;
        for (int i = 0; at != null && i < room.length; i++) {
            double d = Math.hypot(x - at[i][0], y - at[i][1]);
            if (d <= room[i] && d < nearest) {
                nearest = d;
                best = i;
            }
        }
        return best;
    }
}
