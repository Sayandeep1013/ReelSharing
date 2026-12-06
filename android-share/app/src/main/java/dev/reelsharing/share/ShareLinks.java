package dev.reelsharing.share;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class ShareLinks {
    private static final Pattern URL = Pattern.compile("https?://[^\\s<>\\x22]+", Pattern.CASE_INSENSITIVE);
    private static final String[] HOSTS = {
        "instagram.com", "youtube.com", "youtu.be", "reddit.com", "redd.it",
        "tiktok.com", "twitter.com", "x.com", "vimeo.com"
    };

    static String extract(CharSequence... parts) {
        for (CharSequence part : parts) {
            if (part == null || part.length() > 16384) continue;
            Matcher matcher = URL.matcher(part);
            while (matcher.find()) {
                String candidate = matcher.group().replaceAll("[).,;!\\]}'’]+$", "");
                if (candidate.length() > 2048) continue;
                try {
                    URI uri = URI.create(candidate);
                    String host = uri.getHost();
                    if (host == null || uri.getUserInfo() != null
                            || (uri.getPort() != -1 && uri.getPort() != 443)) continue;
                    host = host.toLowerCase(Locale.ROOT);
                    for (String allowed : HOSTS) {
                        if (host.equals(allowed) || host.endsWith("." + allowed)) {
                            return "https://" + host + uri.getRawPath()
                                    + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
                        }
                    }
                } catch (IllegalArgumentException ignored) {
                    // Continue to any other URL in the Android share text.
                }
            }
        }
        return null;
    }

    private ShareLinks() {}
}
