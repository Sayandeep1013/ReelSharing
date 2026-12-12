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
    private final float[] circle;     // what is drawn
    private final float[] room;       // what it needs, with its name underneath
    private float[][] at;
    private int laidOutFor;
    private int down = -1;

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
        circle = new float[n];
        room = new float[n];
        double top = n == 0 ? 1 : Math.max(0.0001, topics.get(0).points);
        for (int i = 0; i < n; i++) {
            names[i] = CollectionViews.shorten(topics.get(i).name, 16);
            circle[i] = dp(9) + dp(25) * (float) Math.sqrt(topics.get(i).points / top);
            room[i] = Math.max(circle[i] + dp(20), words.measureText(names[i]) / 2 + dp(3));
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
            laidOutFor = width;
        }
        setMeasuredDimension(width, Math.round(height));
    }

    @Override protected void onDraw(Canvas canvas) {
        if (at == null) return;
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(Sheet.LINE);
        for (Interests.Link link : links) {
            paint.setStrokeWidth(dp(Math.min(4, link.shared)));
            canvas.drawLine(at[link.from][0], at[link.from][1], at[link.to][0], at[link.to][1], paint);
        }
        for (int i = 0; i < circle.length; i++) {
            float x = at[i][0];
            float y = at[i][1];
            boolean loud = i == 0 && topics.get(i).score == 100;   // orange stays rare: only the strongest
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(loud ? Sheet.SIGNAL : i == down ? Sheet.LINE : Sheet.RAISED);
            canvas.drawCircle(x, y, circle[i], paint);
            if (!loud) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(1));
                paint.setColor(topics.get(i).score >= 0 ? Sheet.MUTED : Sheet.LINE);
                canvas.drawCircle(x, y, circle[i], paint);
            }
            words.setColor(topics.get(i).score >= 0 ? Sheet.TEXT : Sheet.MUTED);
            canvas.drawText(names[i], x, y + circle[i] + dp(14), words);
        }
    }

    @SuppressLint("ClickableViewAccessibility")   // the list next to it does the same by button
    @Override public boolean onTouchEvent(MotionEvent event) {
        int hit = hit(event.getX(), event.getY());
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                down = hit;
                invalidate();
                return hit >= 0;
            case MotionEvent.ACTION_UP:
                if (hit >= 0 && hit == down) picked.on(topics.get(hit).name);
                down = -1;
                invalidate();
                return true;
            case MotionEvent.ACTION_CANCEL:
                down = -1;
                invalidate();
                return true;
            default:
                return true;
        }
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
