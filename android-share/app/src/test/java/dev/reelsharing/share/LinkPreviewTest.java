package dev.reelsharing.share;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

/** The caption and picture shown in the notification right after a share. */
public class LinkPreviewTest {
    /** Shape of Jina Reader's answer for a public Instagram reel (as seen 2026-12-14, trimmed). */
    private static JSONObject instagram() throws Exception {
        return new JSONObject()
                .put("title", "Keyboard Warrior on Instagram: \"\"Scheming Weasel\" by Kevin MacLeod\n\nKeyboard: IBM Model F\"")
                .put("description", "214K likes, 771 comments - playkeyboardwarrior on August 17, 2026: \"\"Scheming Weasel\" by Kevin MacLeod\"")
                .put("content", "![Image 1: playkeyboardwarrior's profile picture](https://cdn.example/me_s150x150.jpg)\n"
                        + "![Image 2: Video by Keyboard Warrior](https://cdn.example/first_frame.jpg)\n")
                .put("metadata", new JSONObject().put("og:image", "https://cdn.example/crop_s640x640.jpg"));
    }

    @Test public void instagramCaptionAuthorAndTheTallPicture() throws Exception {
        LinkPreview.Preview p = LinkPreview.fromReader(instagram());
        assertEquals("Keyboard Warrior", p.author);
        assertEquals("Scheming Weasel\" by Kevin MacLeod", p.title);
        assertTrue(p.caption.contains("Keyboard: IBM Model F"));
        // The page's own picture, not the square og:image crop or the profile picture.
        assertEquals("https://cdn.example/first_frame.jpg", p.image);
    }

    @Test public void descriptionWhenTheTitleHasNoCaption() throws Exception {
        JSONObject data = instagram().put("title", "Instagram").put("content", "");
        LinkPreview.Preview p = LinkPreview.fromReader(data);
        assertEquals("playkeyboardwarrior", p.author);
        assertEquals("Scheming Weasel\" by Kevin MacLeod", p.title);
        assertEquals("https://cdn.example/crop_s640x640.jpg", p.image);
    }

    @Test public void oembedFromYouTubeOrTikTok() throws Exception {
        LinkPreview.Preview p = LinkPreview.fromOembed(new JSONObject()
                .put("title", "Two-apple crumble in 20 minutes #baking")
                .put("author_name", "Chef")
                .put("thumbnail_url", "https://i.ytimg.com/vi/x/hqdefault.jpg"));
        assertEquals("Two-apple crumble in 20 minutes #baking", p.title);
        assertEquals("Chef", p.author);
        assertEquals("https://i.ytimg.com/vi/x/hqdefault.jpg", p.image);
        assertNull(LinkPreview.fromOembed(null));
    }

    @Test public void longCaptionsAreClipped() {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 50; i++) text.append("word ");
        String line = LinkPreview.firstLine("\n\n  " + text);
        assertTrue(line.length() <= 120);
        assertTrue(line.endsWith("…"));
    }

    @Test public void roundTripsThroughJson() throws Exception {
        LinkPreview.Preview p = LinkPreview.fromReader(instagram());
        LinkPreview.Preview back = LinkPreview.Preview.fromJson(new JSONObject(p.toJson().toString()));
        assertEquals(p.title, back.title);
        assertEquals(p.image, back.image);
        assertEquals(p.author, back.author);
    }
}
