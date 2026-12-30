package uz.pricemonitor.fetch;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** URL extraction from shared text and normalization (tracking params stripped, variant params kept). */
public final class UrlTools {
    private static final Pattern WITH_SCHEME = Pattern.compile("(?i)\\bhttps?://[^\\s<>\"'«»`]+");
    private static final Pattern BARE = Pattern.compile(
            "(?i)(?<![\\w/@.])(?:www\\.)?[a-z0-9][a-z0-9-]*(?:\\.[a-z0-9-]+)*\\.(?:uz|com|ru|net|org|shop|store)/[^\\s<>\"'«»`]*");
    private static final Set<String> TRACKING = Set.of(
            "fbclid", "gclid", "yclid", "dclid", "msclkid", "ref", "ref_", "referrer", "_openstat", "igshid", "si",
            "mc_cid", "mc_eid", "utm", "share", "shared", "from_share", "_branch_match_id", "_branch_referrer");

    private UrlTools() {}

    public static List<String> extractUrls(String text) {
        if (text == null || text.isBlank()) return List.of();
        LinkedHashSet<String> out = new LinkedHashSet<>();
        Matcher m = WITH_SCHEME.matcher(text);
        StringBuilder rest = new StringBuilder(text);
        while (m.find()) {
            String u = trimTail(m.group());
            if (isValid(u)) out.add(canonical(u));
            for (int i = m.start(); i < m.end(); i++) rest.setCharAt(i, ' ');
        }
        Matcher b = BARE.matcher(rest);
        while (b.find()) {
            String u = "https://" + trimTail(b.group());
            if (isValid(u)) out.add(canonical(u));
        }
        return new ArrayList<>(out);
    }

    /** Normalized link plus shop-specific fixes, so the bot fetches (and stores) the URL that actually works. */
    public static String canonical(String url) {
        return shopFix(normalize(url));
    }

    /**
     * Uzum product links shared from the app have no language prefix (uzum.uz/product/123). Those return an empty
     * app shell and are disallowed by Uzum's robots.txt; the same page under /uz/ has the full product data.
     */
    static String shopFix(String url) {
        try {
            URI u = new URI(url);
            String host = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
            String path = u.getRawPath() == null ? "" : u.getRawPath();
            if ((host.equals("uzum.uz") || host.equals("www.uzum.uz")) && path.startsWith("/product/")) {
                return "https://uzum.uz/uz" + path + (u.getRawQuery() == null ? "" : "?" + u.getRawQuery());
            }
            return url;
        } catch (URISyntaxException e) {
            return url;
        }
    }

    private static String trimTail(String u) {
        String s = u;
        while (!s.isEmpty() && ".,;:!?)]}>'\"…".indexOf(s.charAt(s.length() - 1)) >= 0) {
            if (s.endsWith(")") && s.contains("(")) break;
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    public static boolean isValid(String url) {
        try {
            URI u = new URI(url);
            String scheme = u.getScheme();
            return u.getHost() != null && u.getHost().contains(".")
                    && ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme));
        } catch (URISyntaxException e) {
            return false;
        }
    }

    /** Lower-cases host, drops fragment, default port and tracking parameters. Keeps variant params like skuId. */
    public static String normalize(String url) {
        try {
            URI u = new URI(url.trim());
            String scheme = u.getScheme().toLowerCase(Locale.ROOT);
            String host = u.getHost().toLowerCase(Locale.ROOT);
            int port = u.getPort();
            if ((scheme.equals("https") && port == 443) || (scheme.equals("http") && port == 80)) port = -1;
            String path = u.getRawPath() == null || u.getRawPath().isEmpty() ? "/" : u.getRawPath();
            if (path.length() > 1 && path.endsWith("/")) path = path.substring(0, path.length() - 1);
            StringBuilder q = new StringBuilder();
            if (u.getRawQuery() != null) {
                for (String part : u.getRawQuery().split("&")) {
                    if (part.isEmpty()) continue;
                    String key = part.split("=", 2)[0].toLowerCase(Locale.ROOT);
                    if (key.startsWith("utm_") || TRACKING.contains(key)) continue;
                    if (q.length() > 0) q.append('&');
                    q.append(part);
                }
            }
            return scheme + "://" + host + (port == -1 ? "" : ":" + port) + path + (q.length() > 0 ? "?" + q : "");
        } catch (Exception e) {
            return url.trim();
        }
    }

    public static String host(String url) {
        try {
            String h = new URI(url).getHost();
            return h == null ? "" : h.toLowerCase(Locale.ROOT);
        } catch (URISyntaxException e) {
            return "";
        }
    }

    public static String resolve(String base, String relative) {
        try {
            return new URI(base).resolve(relative.trim().replace(" ", "%20")).toString();
        } catch (Exception e) {
            return relative;
        }
    }
}
