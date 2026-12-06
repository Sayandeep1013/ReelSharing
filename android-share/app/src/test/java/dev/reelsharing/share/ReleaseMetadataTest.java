package dev.reelsharing.share;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ReleaseMetadataTest {
    private static JSONObject release(String tag) throws Exception {
        return new JSONObject().put("tag_name", tag).put("draft", false).put("prerelease", false)
                .put("assets", new JSONArray().put(new JSONObject()
                        .put("name", ReleasePolicy.ASSET).put("state", "uploaded").put("size", 1024)
                        .put("digest", "sha256:" + "1".repeat(64))
                        .put("browser_download_url", "https://github.com/" + ReleasePolicy.REPO
                                + "/releases/download/" + tag + "/" + ReleasePolicy.ASSET)));
    }

    @Test public void choosesHighestNewerStableAndroidVersion() throws Exception {
        JSONArray rows = new JSONArray().put(release("android-v0.2.0-3"))
                .put(release("android-v0.9.0-90").put("draft", true))
                .put(release("android-v0.8.0-80").put("prerelease", true))
                .put(release("website-v99"))
                .put(release("android-v0.3.0-4"));
        ReleaseUpdates.Candidate found = ReleaseUpdates.select(rows, 2, 9876);
        assertNotNull(found);
        assertEquals(4, found.tag.code);
        assertEquals(9876, found.checkedAt);
        assertEquals(1024, found.bytes);
        assertNull(ReleaseUpdates.select(rows, 4, 10000));
    }

    @Test public void rejectsAmbiguousVersionCodes() throws Exception {
        JSONArray rows = new JSONArray().put(release("android-v0.2.0-3")).put(release("android-v0.3.0-3"));
        assertThrows(ReleaseUpdates.UpdateError.class, () -> ReleaseUpdates.select(rows, 2, 1000));
    }

    @Test public void rejectsMissingDigestOrUnsafeUrl() throws Exception {
        JSONObject noDigest = release("android-v0.2.0-3");
        noDigest.getJSONArray("assets").getJSONObject(0).remove("digest");
        assertThrows(ReleaseUpdates.UpdateError.class, () -> ReleaseUpdates.select(new JSONArray().put(noDigest), 2, 1000));
        JSONObject wrong = release("android-v0.2.0-3");
        wrong.getJSONArray("assets").getJSONObject(0).put("browser_download_url", "https://example.test/unsafe.apk");
        assertThrows(ReleaseUpdates.UpdateError.class, () -> ReleaseUpdates.select(new JSONArray().put(wrong), 2, 1000));
    }
}
