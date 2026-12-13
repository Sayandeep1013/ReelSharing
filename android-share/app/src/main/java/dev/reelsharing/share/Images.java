package dev.reelsharing.share;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.TransitionDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.HttpsURLConnection;

/** Tiny HTTPS image loader for reel covers: downsampled, cached in memory and on disk. */
final class Images {
    private static final int MAX_BYTES = 6 * 1024 * 1024;
    private static final long DISK_BUDGET = 40L * 1024 * 1024;   // covers kept for instant, offline opens
    /** How long a cover takes to fade in the first time it shows. */
    private static final int FADE_MS = 200;

    private static final LruCache<String, Bitmap> CACHE =
            new LruCache<String, Bitmap>((int) (Runtime.getRuntime().maxMemory() / 1024 / 8)) {
                @Override protected int sizeOf(String key, Bitmap value) {
                    return value.getByteCount() / 1024;
                }
            };
    // Each picture's own width, from its file. A bitmap in CACHE may have been decoded small
    // for a little thumbnail: a bigger view must not reuse it (that made covers look soft).
    private static final java.util.Map<String, Integer> NATURAL = new java.util.concurrent.ConcurrentHashMap<>();
    private static final ExecutorService POOL = Executors.newFixedThreadPool(3);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private Images() {}

    /** Load {@code url} into {@code view}, decoded to roughly {@code targetPx} wide. */
    static void load(ImageView view, String url, int targetPx) {
        view.setTag(url);
        view.setImageDrawable(null);
        if (url == null || !url.startsWith("https://")) return;
        Bitmap hit = CACHE.get(url);
        if (hit != null) {
            view.setImageBitmap(hit);   // at once, even if small: the sharp copy replaces it below
            if (sharpEnough(url, hit, targetPx)) return;
        }
        final File disk = diskFile(view.getContext(), url);
        POOL.execute(() -> {
            byte[] data = read(disk);
            if (data == null) {
                data = fetch(url);
                if (data != null) write(disk, data);
            }
            Bitmap bitmap = data == null ? null : decode(url, data, targetPx);
            if (bitmap != null) remember(url, bitmap);
            MAIN.post(() -> {
                if (bitmap == null || !url.equals(view.getTag())) return;
                if (hit != null) {   // a sharper copy of what's showing: swap it in place
                    view.setImageBitmap(bitmap);
                    return;
                }
                // First time on screen: fade the picture in rather than popping it in.
                TransitionDrawable fade = new TransitionDrawable(new Drawable[]{
                        new ColorDrawable(Color.TRANSPARENT), new BitmapDrawable(view.getResources(), bitmap)});
                fade.setCrossFadeEnabled(true);
                view.setImageDrawable(fade);
                fade.startTransition(FADE_MS);
            });
        });
    }

    /** For views that draw a cover themselves: {@code done} gets the bitmap on the main thread (never null). */
    interface Got {
        void got(Bitmap bitmap);
    }

    /** Load {@code url} for drawing by hand, e.g. inside a topic's circle on the map. */
    static void bitmap(Context context, String url, int targetPx, Got done) {
        if (url == null || !url.startsWith("https://")) return;
        Bitmap hit = CACHE.get(url);
        if (hit != null && sharpEnough(url, hit, targetPx)) {
            done.got(hit);
            return;
        }
        final File disk = diskFile(context, url);
        POOL.execute(() -> {
            byte[] data = read(disk);
            if (data == null) {
                data = fetch(url);
                if (data != null) write(disk, data);
            }
            Bitmap bitmap = data == null ? null : decode(url, data, targetPx);
            if (bitmap == null) return;
            remember(url, bitmap);
            MAIN.post(() -> done.got(bitmap));
        });
    }

    /**
     * For background work such as a notification: the picture now (memory, disk, then the
     * network), or null. Blocks, so never on the main thread. Not put in the memory cache: a
     * small decode there would be reused for a full-width cover.
     */
    static Bitmap now(Context context, String url, int targetPx) {
        if (url == null || !url.startsWith("https://")) return null;
        Bitmap hit = CACHE.get(url);
        if (hit != null) return hit;
        File disk = diskFile(context, url);
        byte[] data = read(disk);
        if (data == null) {
            data = fetch(url);
            if (data != null) write(disk, data);
        }
        return data == null ? null : decode(url, data, targetPx);
    }

    /**
     * A cached bitmap is good enough for a view {@code targetPx} wide when it is at least that
     * wide, or already the whole picture. (A decode for width T keeps at least T pixels.)
     */
    static boolean sharpEnough(String url, Bitmap bitmap, int targetPx) {
        Integer natural = NATURAL.get(url);
        int needed = natural == null ? targetPx : Math.min(targetPx, natural);
        return bitmap.getWidth() >= needed;
    }

    /** Keep the biggest decode of each picture: a small one never replaces a sharp one. */
    private static void remember(String url, Bitmap bitmap) {
        Bitmap old = CACHE.get(url);
        if (old == null || old.getWidth() < bitmap.getWidth()) CACHE.put(url, bitmap);
    }

    /** Bytes the stored covers take on the phone. */
    static long size(Context context) {
        File[] files = new File(context.getApplicationContext().getCacheDir(), "covers").listFiles();
        long total = 0;
        if (files != null) for (File f : files) total += f.length();
        return total;
    }

    /** Sign-out or another account: forget every cover. */
    static void clear(Context context) {
        CACHE.evictAll();
        NATURAL.clear();
        File[] files = new File(context.getApplicationContext().getCacheDir(), "covers").listFiles();
        if (files != null) for (File f : files) f.delete();
    }

    private static File diskFile(Context context, String url) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-1");
            StringBuilder name = new StringBuilder();
            for (byte b : sha.digest(url.getBytes(StandardCharsets.UTF_8))) name.append(String.format("%02x", b));
            return new File(new File(context.getApplicationContext().getCacheDir(), "covers"), name.toString());
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] read(File file) {
        if (file == null || !file.isFile()) return null;
        try (InputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) file.length());
            byte[] buffer = new byte[16384];
            for (int n; (n = in.read(buffer)) != -1; ) out.write(buffer, 0, n);
            file.setLastModified(System.currentTimeMillis());   // recently shown covers are kept longest
            return out.toByteArray();
        } catch (IOException e) {
            return null;
        }
    }

    private static synchronized void write(File file, byte[] data) {
        if (file == null) return;
        File dir = file.getParentFile();
        if (dir == null || (!dir.isDirectory() && !dir.mkdirs())) return;
        File temp = new File(dir, file.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(temp)) {
            out.write(data);
        } catch (IOException e) {
            temp.delete();
            return;
        }
        if (!temp.renameTo(file)) temp.delete();
        trim(dir);
    }

    /** Drop the least recently shown covers once the folder passes its budget. */
    private static void trim(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return;
        long total = 0;
        for (File f : files) total += f.length();
        if (total <= DISK_BUDGET) return;
        Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (File f : files) {
            if (total <= DISK_BUDGET * 3 / 4) break;
            total -= f.length();
            f.delete();
        }
    }

    private static Bitmap decode(String url, byte[] data, int targetPx) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        if (bounds.outWidth <= 0) return null;
        NATURAL.put(url, bounds.outWidth);
        BitmapFactory.Options options = new BitmapFactory.Options();
        int sample = 1;
        while (bounds.outWidth / (sample * 2) >= Math.max(targetPx, 1)) sample *= 2;
        options.inSampleSize = sample;
        return BitmapFactory.decodeByteArray(data, 0, data.length, options);
    }

    private static byte[] fetch(String address) {
        HttpsURLConnection conn = null;
        try {
            conn = (HttpsURLConnection) new URL(address).openConnection();
            conn.setConnectTimeout(10_000);
            conn.setReadTimeout(20_000);
            conn.setRequestProperty("User-Agent", "ReelSharing-Android");
            if (conn.getResponseCode() != 200) return null;
            String type = conn.getContentType();
            if (type == null || !type.startsWith("image/")) return null;
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                for (int n; (n = in.read(buffer)) != -1; ) {
                    if (out.size() + n > MAX_BYTES) return null;
                    out.write(buffer, 0, n);
                }
                return out.toByteArray();
            }
        } catch (IOException | RuntimeException e) {
            return null; // a missing cover just leaves the frame empty
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
