package dev.reelsharing.share;

import java.net.URI;

public final class ReleasePolicyTest {
    private static void yes(boolean valid) { if (!valid) throw new AssertionError(); }
    private static void no(boolean valid) { yes(!valid); }

    public static void main(String[] args) {
        ReleasePolicy.Tag update = ReleasePolicy.parseTag("android-v0.2.0-3");
        yes(update.code == 3 && update.version.equals("0.2.0"));
        yes(ReleasePolicy.newer(update, 2));
        no(ReleasePolicy.newer(update, 3));
        no(ReleasePolicy.newer(update, 4));
        for (String bad : new String[]{"v0.2.0-3", "android-v0.2.0-0", "android-v00.2.0-3",
                "android-v0.2.0-03", "android-v0.2.0-3-rc1", "android-v0.2.0-2100000001",
                "android-v0.2.0-2147483648", "android-v0.2.0-9999999999"}) {
            yes(ReleasePolicy.parseTag(bad) == null);
        }
        String asset = "https://github.com/Sayandeep1013/ReelSharing/releases/download/android-v0.2.0-3/ReelSharing-android.apk";
        yes(ReleasePolicy.exactAsset(URI.create(asset), update));
        no(ReleasePolicy.exactAsset(URI.create(asset + "?token=1"), update));
        no(ReleasePolicy.exactAsset(URI.create(asset.replace("ReelSharing/releases", "Other/releases")), update));
        no(ReleasePolicy.exactAsset(URI.create(asset.replace("github.com", "github.com.example.test")), update));
        no(ReleasePolicy.exactAsset(URI.create(asset.replace("github.com", "user@github.com")), update));
        no(ReleasePolicy.exactAsset(URI.create(asset.replace("github.com", "github.com:443")), update));
        yes(ReleasePolicy.downloadHop(URI.create("https://release-assets.githubusercontent.com/github-production-release-asset-2e65be/3/asset?sig=opaque"), update));
        no(ReleasePolicy.downloadHop(URI.create("https://release-assets.githubusercontent.com/other/asset"), update));
        no(ReleasePolicy.downloadHop(URI.create("https://example.com/github-production-release-asset-2e65be/3/asset"), update));
        String digest = "sha256:" + "0".repeat(64);
        yes(ReleasePolicy.validIntegrity(digest, 1024));
        no(ReleasePolicy.validIntegrity(digest, 0));
        no(ReleasePolicy.validIntegrity(digest, ReleasePolicy.MAX_APK + 1));
        no(ReleasePolicy.validIntegrity("sha256:bad", 1024));
        yes(ReleasePolicy.fresh(20, 20 + ReleasePolicy.MAX_AGE_MS));
        no(ReleasePolicy.fresh(20, 20 + ReleasePolicy.MAX_AGE_MS + 1));
        no(ReleasePolicy.fresh(20, 19));
        long now = 1_000_000_000L;
        yes(ReleasePolicy.shouldAutoCheck(0, now));
        no(ReleasePolicy.shouldAutoCheck(now, now + 1));
        yes(ReleasePolicy.shouldAutoCheck(now, now + ReleasePolicy.NOTICE_INTERVAL_MS));
        yes(ReleasePolicy.shouldAutoCheck(now + 1, now));
        yes(ReleasePolicy.hasFreshNotice(3, 2, now, now + 1));
        no(ReleasePolicy.hasFreshNotice(3, 3, now, now + 1));
        no(ReleasePolicy.hasFreshNotice(3, 2, now, now + ReleasePolicy.NOTICE_INTERVAL_MS));
        System.out.println("ReleasePolicyTest passed");
    }
}
