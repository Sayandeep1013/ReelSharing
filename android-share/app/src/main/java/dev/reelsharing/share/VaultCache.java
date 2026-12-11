package dev.reelsharing.share;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.regex.Pattern;

/**
 * The last vault the phone saw, kept in app-private storage so the app opens instantly
 * on it while the (possibly sleeping) server is asked for a fresh copy. Cleared on
 * sign-out and on every new sign-in, so one account never sees another's saves.
 */
final class VaultCache {
    private static final String DIR = "vault-cache";
    private static final String VAULT = "vault.json";
    private static final String NOTES = "notes";
    private static final int MAX_NOTES = 60;
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9-]{1,64}");
    private static final Object LOCK = new Object();

    /** A cached recap + list and when it was fetched. */
    static final class Vault {
        final JSONObject recap;
        final JSONArray notes;
        final long savedAt;

        Vault(JSONObject recap, JSONArray notes, long savedAt) {
            this.recap = recap;
            this.notes = notes;
            this.savedAt = savedAt;
        }
    }

    private VaultCache() {}

    static Vault vault(Context context) {
        String raw = read(new File(dir(context), VAULT));
        if (raw == null) return null;
        try {
            JSONObject saved = new JSONObject(raw);
            JSONObject recap = saved.optJSONObject("recap");
            JSONArray notes = saved.optJSONArray("notes");
            if (recap == null || notes == null) return null;
            return new Vault(recap, notes, saved.optLong("saved_at", 0));
        } catch (Exception e) {
            return null;
        }
    }

    static void saveVault(Context context, JSONObject recap, JSONArray notes) {
        if (recap == null || notes == null) return;
        try {
            write(new File(dir(context), VAULT), new JSONObject().put("recap", recap).put("notes", notes)
                    .put("saved_at", System.currentTimeMillis()).toString());
        } catch (Exception ignored) {
            // A missing cache only means the next open shows the loading skeleton.
        }
    }

    /** The full note as last opened, or null. */
    static JSONObject note(Context context, String id) {
        File file = noteFile(context, id);
        String raw = file == null ? null : read(file);
        if (raw == null) return null;
        try {
            return new JSONObject(raw);
        } catch (Exception e) {
            return null;
        }
    }

    static void saveNote(Context context, JSONObject note) {
        File file = note == null ? null : noteFile(context, note.optString("id"));
        if (file == null) return;
        try {
            write(file, note.toString());
            trimNotes(file.getParentFile());
        } catch (Exception ignored) {
            // Best effort.
        }
    }

    /** The note's row from the cached list (title, cover, platform), or null. */
    static JSONObject row(Context context, String id) {
        Vault vault = vault(context);
        if (vault == null || id == null) return null;
        for (int i = 0; i < vault.notes.length(); i++) {
            JSONObject row = vault.notes.optJSONObject(i);
            if (row != null && id.equals(row.optString("id"))) return row;
        }
        return null;
    }

    /** A deleted save must not come back from the cache while offline. */
    static void forget(Context context, String id) {
        File file = noteFile(context, id);
        synchronized (LOCK) {
            if (file != null) file.delete();
            Vault vault = vault(context);
            if (vault == null) return;
            JSONArray kept = new JSONArray();
            for (int i = 0; i < vault.notes.length(); i++) {
                JSONObject row = vault.notes.optJSONObject(i);
                if (row != null && !id.equals(row.optString("id"))) kept.put(row);
            }
            try {
                write(new File(dir(context), VAULT), new JSONObject().put("recap", vault.recap).put("notes", kept)
                        .put("saved_at", vault.savedAt).toString());
            } catch (Exception ignored) {
                // Next refresh corrects it.
            }
        }
    }

    static void clear(Context context) {
        synchronized (LOCK) {
            File dir = dir(context);
            File[] notes = new File(dir, NOTES).listFiles();
            if (notes != null) for (File f : notes) f.delete();
            new File(dir, NOTES).delete();
            new File(dir, VAULT).delete();
        }
    }

    // ── Files ──────────────────────────────────────────────────────────────

    private static File dir(Context context) {
        return new File(context.getApplicationContext().getFilesDir(), DIR);
    }

    private static File noteFile(Context context, String id) {
        if (id == null || !SAFE_ID.matcher(id).matches()) return null;
        return new File(new File(dir(context), NOTES), id + ".json");
    }

    private static String read(File file) {
        synchronized (LOCK) {
            if (!file.isFile()) return null;
            try (InputStream in = new FileInputStream(file)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                for (int n; (n = in.read(buffer)) != -1; ) out.write(buffer, 0, n);
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                return null;
            }
        }
    }

    /** Write to a temp file and rename, so a crash never leaves half a cache behind. */
    private static void write(File file, String text) throws IOException {
        synchronized (LOCK) {
            File parent = file.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("No cache dir");
            File temp = new File(parent, file.getName() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            if (!temp.renameTo(file)) {
                temp.delete();
                throw new IOException("Couldn't replace " + file.getName());
            }
        }
    }

    private static void trimNotes(File folder) {
        synchronized (LOCK) {
            File[] files = folder == null ? null : folder.listFiles((d, name) -> name.endsWith(".json"));
            if (files == null || files.length <= MAX_NOTES) return;
            Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified())); // API 23: no comparingLong
            for (int i = 0; i < files.length - MAX_NOTES; i++) files[i].delete();
        }
    }
}
