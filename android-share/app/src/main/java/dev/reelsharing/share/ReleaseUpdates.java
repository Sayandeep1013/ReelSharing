package dev.reelsharing.share;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Set;
import javax.net.ssl.HttpsURLConnection;

final class ReleaseUpdates {
    static final class UpdateError extends IOException { UpdateError(String message) { super(message); } }
    private static final URI RELEASES = URI.create("https://api.github.com/repos/"
            + ReleasePolicy.REPO + "/releases?per_page=30");
    private static final int MAX_METADATA = 1_048_576;
    private static final long MAX_FETCH_MS = 60_000L;

    static final class Candidate {
        final ReleasePolicy.Tag tag;
        final URI url;
        final long bytes, checkedAt;
        final String digest;
        Candidate(ReleasePolicy.Tag tag, URI url, long bytes, String digest, long checkedAt) {
            this.tag = tag;
            this.url = url;
            this.bytes = bytes;
            this.digest = digest;
            this.checkedAt = checkedAt;
        }
    }

    static Candidate check(long installed) throws Exception {
        HttpsURLConnection connection = connection(RELEASES);
        try {
            connection.setRequestProperty("Accept", "application/vnd.github+json");
            connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            int status = connection.getResponseCode();
            if (status == 403 || status == 429) throw new UpdateError("GitHub is rate-limiting update checks. Try later.");
            if (status != 200) throw new UpdateError("Couldn't check GitHub for updates.");
            try (InputStream in = connection.getInputStream()) {
                byte[] buffer = new byte[8192];
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                long started = SystemClock.elapsedRealtime();
                for (int count; (count = in.read(buffer)) != -1; ) {
                    if (out.size() + count > MAX_METADATA) throw new UpdateError("Update metadata is too large.");
                    if (SystemClock.elapsedRealtime() - started > MAX_FETCH_MS) throw new UpdateError("Update check timed out.");
                    out.write(buffer, 0, count);
                }
                return select(new JSONArray(new String(out.toByteArray(), StandardCharsets.UTF_8)), installed,
                        SystemClock.elapsedRealtime());
            }
        } finally {
            connection.disconnect();
        }
    }

    static Candidate select(JSONArray releases, long installed, long now) throws Exception {
        ReleasePolicy.Tag best = null;
        JSONObject selected = null;
        Set<Integer> codes = new HashSet<>();
        for (int i = 0; i < releases.length(); i++) {
            JSONObject row = releases.optJSONObject(i);
            if (row == null || !Boolean.FALSE.equals(row.opt("draft"))
                    || !Boolean.FALSE.equals(row.opt("prerelease"))) continue;
            ReleasePolicy.Tag tag = ReleasePolicy.parseTag(row.optString("tag_name", null));
            if (!ReleasePolicy.newer(tag, installed)) continue;
            if (!codes.add(tag.code)) throw new UpdateError("Multiple releases use the same Android version code.");
            if (best == null || tag.code > best.code) {
                best = tag;
                selected = row;
            }
        }
        if (best == null) return null;
        JSONArray assets = selected.optJSONArray("assets");
        JSONObject apk = null;
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject asset = assets.optJSONObject(i);
                if (asset != null && ReleasePolicy.ASSET.equals(asset.optString("name"))) {
                    if (apk != null) throw new UpdateError("The Android release lists multiple APKs.");
                    apk = asset;
                }
            }
        }
        if (apk == null || !"uploaded".equals(apk.optString("state"))) {
            throw new UpdateError("The Android release doesn't contain a completed APK upload.");
        }
        Object rawSize = apk.opt("size");
        long size = rawSize instanceof Integer || rawSize instanceof Long ? ((Number) rawSize).longValue() : -1;
        String digest = apk.optString("digest", null);
        URI url;
        try {
            url = URI.create(apk.optString("browser_download_url"));
        } catch (IllegalArgumentException error) {
            throw new UpdateError("The Android release has an invalid download URL.");
        }
        if (!ReleasePolicy.validIntegrity(digest, size) || !ReleasePolicy.exactAsset(url, best)) {
            throw new UpdateError("The Android release metadata couldn't be verified.");
        }
        return new Candidate(best, url, size, digest.substring("sha256:".length()), now);
    }

    static File download(Context context, Candidate candidate) throws Exception {
        if (!ReleasePolicy.fresh(candidate.checkedAt, SystemClock.elapsedRealtime())) {
            throw new UpdateError("That update check expired. Check for updates again.");
        }
        URI url = candidate.url;
        long started = SystemClock.elapsedRealtime();
        for (int hop = 0; hop < 4; hop++) {
            if (!ReleasePolicy.downloadHop(url, candidate.tag)) throw new UpdateError("Unexpected update download location.");
            HttpsURLConnection connection = connection(url);
            try {
                int status = connection.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) throw new UpdateError("Incomplete update download redirect.");
                    url = url.resolve(location);
                    continue;
                }
                if (status != 200) throw new UpdateError("Couldn't download the update from GitHub.");
                return saveAndVerify(context, candidate, connection, started);
            } finally {
                connection.disconnect();
            }
        }
        throw new UpdateError("Too many update download redirects.");
    }

    private static File saveAndVerify(Context context, Candidate update, HttpsURLConnection connection,
                                      long started) throws Exception {
        File apk = File.createTempFile("reelsharing-update-", ".apk", context.getCacheDir());
        boolean ready = false;
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            long bytes = 0;
            byte[] buffer = new byte[16384];
            try (InputStream in = connection.getInputStream(); FileOutputStream out = new FileOutputStream(apk)) {
                for (int count; (count = in.read(buffer)) != -1; ) {
                    bytes += count;
                    if (bytes > update.bytes || SystemClock.elapsedRealtime() - started > MAX_FETCH_MS) {
                        throw new UpdateError("Update download exceeded its size or time limit.");
                    }
                    sha256.update(buffer, 0, count);
                    out.write(buffer, 0, count);
                }
            }
            if (bytes != update.bytes || !hex(sha256.digest()).equals(update.digest)) {
                throw new UpdateError("Downloaded APK didn't match the published checksum.");
            }
            verifyPackage(context, apk, update);
            ready = true;
            return apk;
        } finally {
            if (!ready) apk.delete();
        }
    }

    @SuppressWarnings("deprecation")
    private static void verifyPackage(Context context, File apk, Candidate update) throws Exception {
        PackageManager pm = context.getPackageManager();
        int flags = Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
        PackageInfo incoming = pm.getPackageArchiveInfo(apk.getAbsolutePath(), flags);
        PackageInfo current = pm.getPackageInfo(context.getPackageName(), flags);
        if (incoming == null || !ReleasePolicy.PACKAGE.equals(incoming.packageName)
                || !current.packageName.equals(incoming.packageName) || version(incoming) != update.tag.code
                || !update.tag.version.equals(incoming.versionName) || version(incoming) <= version(current)) {
            throw new UpdateError("This APK is not a newer matching ReelSharing build.");
        }
        Set<Signature> existing = signers(current);
        if (existing.isEmpty() || !existing.equals(signers(incoming))) {
            throw new UpdateError("APK signing certificate does not match your installed app.");
        }
    }

    @SuppressWarnings("deprecation")
    private static Set<Signature> signers(PackageInfo info) {
        Signature[] values = Build.VERSION.SDK_INT >= 28
                ? info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners()
                : info.signatures;
        Set<Signature> result = new HashSet<>();
        if (values != null) for (Signature value : values) result.add(value);
        return result;
    }

    @SuppressWarnings("deprecation")
    private static long version(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    private static HttpsURLConnection connection(URI uri) throws IOException {
        HttpsURLConnection connection = (HttpsURLConnection) uri.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(12_000);
        connection.setReadTimeout(16_000);
        connection.setRequestProperty("User-Agent", "ReelSharing-Android-Updater");
        return connection;
    }

    private static String hex(byte[] bytes) {
        final char[] table = "0123456789abcdef".toCharArray();
        char[] value = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            value[i * 2] = table[(bytes[i] >>> 4) & 15];
            value[i * 2 + 1] = table[bytes[i] & 15];
        }
        return new String(value);
    }

    private ReleaseUpdates() {}
}
