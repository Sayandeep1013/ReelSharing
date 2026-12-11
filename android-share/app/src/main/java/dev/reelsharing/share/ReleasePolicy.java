package dev.reelsharing.share;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class ReleasePolicy {
    static final String REPO = "Sayandeep1013/ReelSharing";
    static final String PACKAGE = "dev.reelsharing.share";
    static final String ASSET = "ReelSharing-android.apk";
    static final long MAX_APK = 32L * 1024 * 1024;
    static final long NOTICE_INTERVAL_MS = 6L * 60 * 60 * 1000;   // look for a new version every 6 hours
    static final long MAX_AGE_MS = 10L * 60 * 1000;
    private static final String PART = "(?:0|[1-9][0-9]{0,3})";
    private static final Pattern TAG = Pattern.compile("android-v(" + PART + "\\." + PART + "\\." + PART + ")-([1-9][0-9]{0,9})");
    private static final Pattern DIGEST = Pattern.compile("sha256:[0-9a-f]{64}");

    static Tag parseTag(String tag) {
        if (tag == null) return null;
        Matcher match = TAG.matcher(tag);
        if (!match.matches()) return null;
        try {
            int value = Integer.parseInt(match.group(2));
            if (value <= 2_100_000_000) return new Tag(tag, match.group(1), value);
        } catch (NumberFormatException ignored) { }
        return null;
    }

    static boolean newer(Tag tag, long installed) {
        return tag != null && tag.code > installed;
    }

    static boolean fresh(long checkedAt, long now) {
        return checkedAt >= 0 && now >= checkedAt && now - checkedAt <= MAX_AGE_MS;
    }

    static boolean shouldAutoCheck(long attemptedAt, long now) {
        return attemptedAt <= 0 || now < attemptedAt || now - attemptedAt >= NOTICE_INTERVAL_MS;
    }

    static boolean hasFreshNotice(long version, long installed, long foundAt, long now) {
        return version > installed && foundAt > 0 && now >= foundAt && now - foundAt < NOTICE_INTERVAL_MS;
    }

    static boolean validIntegrity(String digest, long size) {
        return digest != null && DIGEST.matcher(digest).matches() && size > 0 && size <= MAX_APK;
    }

    private static boolean safeHttps(URI uri) {
        return uri != null && "https".equals(uri.getScheme()) && uri.getHost() != null
                && uri.getRawUserInfo() == null && uri.getPort() == -1 && uri.getRawFragment() == null;
    }

    static boolean exactAsset(URI uri, Tag tag) {
        if (tag == null || !safeHttps(uri) || !"github.com".equals(uri.getHost().toLowerCase(Locale.ROOT))
                || uri.getRawQuery() != null) return false;
        String prefix = "/" + REPO + "/releases/download/";
        String path = uri.getRawPath();
        return path.regionMatches(true, 0, prefix, 0, prefix.length())
                && path.substring(prefix.length()).equals(tag.raw + "/" + ASSET);
    }

    static boolean downloadHop(URI uri, Tag tag) {
        if (!safeHttps(uri)) return false;
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (host.equals("github.com")) return exactAsset(uri, tag);
        return (host.equals("release-assets.githubusercontent.com") || host.equals("objects.githubusercontent.com"))
                && uri.getRawPath().startsWith("/github-production-release-asset");
    }

    static final class Tag {
        final String raw, version;
        final int code;
        Tag(String raw, String version, int code) { this.raw = raw; this.version = version; this.code = code; }
    }

    private ReleasePolicy() {}
}
