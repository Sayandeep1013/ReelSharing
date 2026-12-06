package dev.reelsharing.share;

import java.net.URI;

/** Only an exact, unambiguous Supabase PKCE callback can exchange a code. */
final class AuthReturn {
    private static URI verified(String value) {
        if (value == null || value.length() > 4096) return null;
        try {
            URI uri = URI.create(value);
            if ("dev.reelsharing.share".equals(uri.getScheme())
                    && "auth".equals(uri.getRawAuthority())
                    && "/callback".equals(uri.getRawPath())
                    && uri.getRawFragment() == null) return uri;
        } catch (IllegalArgumentException ignored) { }
        return null;
    }

    static boolean isCallback(String value) { return verified(value) != null; }

    static String code(String value) {
        URI uri = verified(value);
        if (uri == null || uri.getRawQuery() == null) return null;
        String found = null;
        for (String part : uri.getRawQuery().split("&")) {
            int equals = part.indexOf('=');
            String name = equals < 0 ? part : part.substring(0, equals);
            if ("error".equals(name) || "error_code".equals(name)) return null;
            if (!"code".equals(name)) continue;
            String code = equals < 0 ? "" : part.substring(equals + 1);
            if (found != null || !code.matches("[A-Za-z0-9._~-]{1,1024}")) return null;
            found = code;
        }
        return found;
    }

    private AuthReturn() {}
}
