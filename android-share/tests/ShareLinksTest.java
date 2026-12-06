package dev.reelsharing.share;

public final class ShareLinksTest {
    static void expect(String expected, CharSequence... shared) {
        String actual = ShareLinks.extract(shared);
        if (!java.util.Objects.equals(expected, actual)) throw new AssertionError(
                "Expected " + expected + " but got " + actual);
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
        System.out.println("ShareLinksTest passed");
    }
}
