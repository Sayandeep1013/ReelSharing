package dev.reelsharing.share;

public final class ShareLinksTest {
    static void expect(String expected, CharSequence... shared) {
        String actual = ShareLinks.extract(shared);
        if (!java.util.Objects.equals(expected, actual)) throw new AssertionError(
                "Expected " + expected + " but got " + actual);
    }
    static void same(String expected, String... links) {
        for (String link : links) {
            String actual = ShareLinks.key(link);
            if (!expected.equals(actual)) throw new AssertionError(link + " -> " + actual + ", expected " + expected);
        }
    }
    public static void main(String[] args) {
        expect("https://www.instagram.com/reel/ABC/?igsh=example",
                "Check this out! https://www.instagram.com/reel/ABC/?igsh=example");
        expect("https://youtu.be/abc123?si=example", "Title (https://youtu.be/abc123?si=example).");
        expect("https://www.youtube.com/shorts/abc", "https://www.youtube.com/shorts/abc");
        expect("https://www.reddit.com/r/example/s/abc", null,
                "https://www.reddit.com/r/example/s/abc");
        expect("https://v.redd.it/123", "https://example.com/nothing\nhttps://v.redd.it/123");
        expect("https://youtu.be/abc", "http://YOUTU.BE/abc#ignored");
        expect(null, "", null, "some message with no link");
        expect(null, "https://youtube.com.example.com/watch?v=123");
        expect(null, "https://notreddit.com/path");
        expect(null, "http://x.com@127.0.0.1/path");
        expect(null, "http://foo@www.reddit.com/example");
        expect(null, "https://www.youtube.com:8080/watch");
        expect(null, "file:///etc/hosts");
        expect(null, "https://youtu.be/" + "a".repeat(2048));
        // The same video, however its link was written.
        same("instagram:DcKEtl5tuiM", "https://www.instagram.com/reel/DcKEtl5tuiM/?igsh=abc",
                "https://instagram.com/reels/DcKEtl5tuiM", "https://m.instagram.com/someone/reel/DcKEtl5tuiM/");
        same("instagram:Cxyz", "https://www.instagram.com/p/Cxyz/?img_index=1");
        same("youtube:abc123", "https://youtu.be/abc123?si=x", "https://www.youtube.com/watch?v=abc123&t=4",
                "https://m.youtube.com/shorts/abc123/", "https://youtube.com/watch?feature=share&v=abc123");
        same("tiktok.com/@a/video/42", "https://www.tiktok.com/@a/video/42?is_from_webapp=1");
        same("reddit.com/r/x/comments/1/y", "https://old.reddit.com/r/x/comments/1/y/");
        if (ShareLinks.key("not a link") != null || ShareLinks.key(null) != null) throw new AssertionError("junk key");
        if (!"DcKEtl5tuiM".equals(ShareLinks.keyToken("instagram:DcKEtl5tuiM"))) throw new AssertionError("token");
        if (!"42".equals(ShareLinks.keyToken("tiktok.com/@a/video/42"))) throw new AssertionError("token path");
        if (!"instagram".equals(ShareLinks.platform("https://www.instagram.com/reel/A/"))
                || !"youtube".equals(ShareLinks.platform("https://youtu.be/a"))
                || !"reddit".equals(ShareLinks.platform("https://v.redd.it/1"))) throw new AssertionError("platform");
        if (!"Instagram reel".equals(ShareLinks.describe("https://www.instagram.com/reel/A/"))
                || !"YouTube short".equals(ShareLinks.describe("https://youtube.com/shorts/a"))
                || !"Reddit post".equals(ShareLinks.describe("https://www.reddit.com/r/x/comments/1/y"))
                || !"Instagram post".equals(ShareLinks.describe("https://www.instagram.com/p/C/"))) throw new AssertionError("describe");
        System.out.println("ShareLinksTest passed");
    }
}
