package dev.reelsharing.share;

import java.util.Objects;

public final class AuthReturnTest {
    private static final String CALLBACK = "dev.reelsharing.share://auth/callback";
    private static void expect(String code, String url) {
        if (!Objects.equals(code, AuthReturn.code(url))) throw new AssertionError("Unexpected callback parse");
    }

    public static void main(String[] args) {
        expect("951fd267-29aa-4d85-abfe-ffecfd8dfa11", CALLBACK + "?code=951fd267-29aa-4d85-abfe-ffecfd8dfa11");
        expect("abc-123", CALLBACK + "?flow_id=opaque&code=abc-123");
        expect(null, CALLBACK + "?code=a&code=b");
        expect(null, CALLBACK + "?code=a&error=access_denied");
        expect(null, CALLBACK + "?code=a&error_code=403");
        expect(null, CALLBACK + "#access_token=abc");
        expect(null, CALLBACK + "?code=a%0a");
        expect(null, CALLBACK + "?code=");
        expect(null, CALLBACK + "?%63ode=a");
        expect(null, "https://example.test/callback?code=a");
        expect(null, "dev.reelsharing.share://auth.evil.test/callback?code=a");
        expect(null, "dev.reelsharing.share://auth@evil.test/callback?code=a");
        expect(null, "dev.reelsharing.share://auth/%63allback?code=a");
        if (!AuthReturn.isCallback(CALLBACK + "?error=access_denied")) throw new AssertionError("Rejected provider error URI");
        System.out.println("AuthReturnTest passed");
    }
}
