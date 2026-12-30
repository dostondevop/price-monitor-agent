package uz.pricemonitor.fetch;

import org.springframework.stereotype.Component;
import uz.pricemonitor.config.AppProperties;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * Safe HTTP GET: SSRF checks on every hop, manual redirects (max 5), gzip with a decompressed-size cap,
 * hard byte caps and honest headers. Shop cookies live in memory only (needed for Uzum's language redirect);
 * the user's browser cookies are never used.
 */
@Component
public class SafeFetcher {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(SafeFetcher.class);
    public static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36 "
                    + "PriceMonitorBot/1.0 (personal price tracker)";
    private static final int MAX_REDIRECTS = 5;
    private static final Pattern CAPTCHA = Pattern.compile(
            "(?i)(g-recaptcha|hcaptcha|cf-chl-|challenge-platform|cf_chl_opt|captcha-container|smartcaptcha|"
                    + "<title>\\s*(Attention Required|Just a moment|Access denied|Доступ ограничен))");

    private final HttpClient client;
    private final Duration requestTimeout;
    private final int maxPageBytes;
    private final Set<Integer> allowedPorts;

    public SafeFetcher(AppProperties props) {
        CookieManager cookies = new CookieManager(null, SafeFetcher::sameSiteCookie);
        this.client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(15))
                .cookieHandler(cookies)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
        this.requestTimeout = Duration.ofSeconds(props.getRequestTimeoutSeconds());
        this.maxPageBytes = props.getMaxResponseBytes();
        this.allowedPorts = props.allowedPortSet();
    }

    public FetchResult page(String url) {
        return fetch(url, maxPageBytes, "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8");
    }

    public FetchResult json(String url) {
        return fetch(url, maxPageBytes, "application/json,*/*;q=0.5");
    }

    public FetchResult image(String url) {
        return fetch(url, 1024 * 1024, "image/avif,image/webp,image/png,image/jpeg,*/*;q=0.5");
    }

    /**
     * One GET with redirects. A timeout or network/DNS failure is retried once after 3 s (flaky DNS or a dropped
     * connection should not count as a failed check); blocks, 404s and size limits are never retried.
     */
    public FetchResult fetch(String url, int maxBytes, String accept) {
        FetchResult r = fetchOnce(url, maxBytes, accept);
        if (r.status() == FetchResult.Status.TIMEOUT || r.status() == FetchResult.Status.NETWORK) {
            log.warn("fetch {} failed ({} {} after {} ms), retrying once", url, r.status(), r.error(), r.millis());
            try {
                Thread.sleep(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return r;
            }
            FetchResult second = fetchOnce(url, maxBytes, accept);
            if (second.ok()) log.info("fetch {} succeeded on retry ({} ms)", url, second.millis());
            return second;
        }
        if (r.millis() > 10_000) log.warn("slow fetch {}: {} ms (status {})", url, r.millis(), r.status());
        return r;
    }

    private FetchResult fetchOnce(String url, int maxBytes, String accept) {
        long t0 = System.currentTimeMillis();
        String current = url;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            URI uri;
            try {
                uri = NetGuard.check(current, allowedPorts);
            } catch (NetGuard.UnresolvedHostException e) {
                return FetchResult.fail(FetchResult.Status.NETWORK, current, e.getMessage(), System.currentTimeMillis() - t0);
            } catch (NetGuard.UnsafeUrlException e) {
                return FetchResult.fail(FetchResult.Status.UNSAFE, current, e.getMessage(), System.currentTimeMillis() - t0);
            }
            HttpRequest req = HttpRequest.newBuilder(uri)
                    .timeout(requestTimeout)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", accept)
                    .header("Accept-Language", "uz,ru;q=0.9,en;q=0.8")
                    .header("Accept-Encoding", "gzip")
                    .GET().build();
            HttpResponse<InputStream> resp;
            try {
                resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
            } catch (HttpTimeoutException e) {
                return FetchResult.fail(FetchResult.Status.TIMEOUT, current, "timeout", System.currentTimeMillis() - t0);
            } catch (IOException e) {
                return FetchResult.fail(FetchResult.Status.NETWORK, current, e.getClass().getSimpleName(), System.currentTimeMillis() - t0);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return FetchResult.fail(FetchResult.Status.NETWORK, current, "interrupted", System.currentTimeMillis() - t0);
            }
            int code = resp.statusCode();
            if (code >= 300 && code < 400 && code != 304) {
                String loc = resp.headers().firstValue("Location").orElse(null);
                closeQuietly(resp.body());
                if (loc == null) {
                    return new FetchResult(FetchResult.Status.HTTP_ERROR, code, current, null, null, "redirect without location",
                            System.currentTimeMillis() - t0);
                }
                current = UrlTools.resolve(current, loc);
                continue;
            }
            long declared = resp.headers().firstValueAsLong("Content-Length").orElse(-1);
            String encoding = resp.headers().firstValue("Content-Encoding").orElse("").toLowerCase(Locale.ROOT);
            String contentType = resp.headers().firstValue("Content-Type").orElse(null);
            byte[] body;
            try (InputStream raw = resp.body()) {
                if (!encoding.contains("gzip") && declared > maxBytes) {
                    return new FetchResult(FetchResult.Status.TOO_LARGE, code, current, null, contentType, "too large",
                            System.currentTimeMillis() - t0);
                }
                InputStream in = encoding.contains("gzip") ? new GZIPInputStream(new CappedInputStream(raw, maxBytes + 1L)) : raw;
                body = readCapped(in, maxBytes);
            } catch (TooLargeException e) {
                return new FetchResult(FetchResult.Status.TOO_LARGE, code, current, null, contentType, "too large",
                        System.currentTimeMillis() - t0);
            } catch (HttpTimeoutException e) {
                return FetchResult.fail(FetchResult.Status.TIMEOUT, current, "timeout", System.currentTimeMillis() - t0);
            } catch (IOException e) {
                return FetchResult.fail(FetchResult.Status.NETWORK, current, e.getClass().getSimpleName(), System.currentTimeMillis() - t0);
            }
            long ms = System.currentTimeMillis() - t0;
            if (code == 404 || code == 410) {
                return new FetchResult(FetchResult.Status.NOT_FOUND, code, current, body, contentType, "not found", ms);
            }
            if (code == 403 || code == 429 || code == 451) {
                return new FetchResult(FetchResult.Status.BLOCKED, code, current, body, contentType, "http " + code, ms);
            }
            if (code < 200 || code >= 300) {
                if (code == 503 && looksBlocked(body)) {
                    return new FetchResult(FetchResult.Status.BLOCKED, code, current, body, contentType, "challenge", ms);
                }
                return new FetchResult(FetchResult.Status.HTTP_ERROR, code, current, body, contentType, "http " + code, ms);
            }
            if (contentType != null && contentType.contains("html") && looksBlocked(body)) {
                return new FetchResult(FetchResult.Status.BLOCKED, code, current, body, contentType, "captcha", ms);
            }
            return new FetchResult(FetchResult.Status.OK, code, current, body, contentType, null, ms);
        }
        return FetchResult.fail(FetchResult.Status.HTTP_ERROR, current, "too many redirects", System.currentTimeMillis() - t0);
    }

    /**
     * Accepts a cookie only for the server's own domain or a parent of it (id.uzum.uz may set "domain=uzum.uz").
     * Java's ACCEPT_ORIGINAL_SERVER rejects exactly that case, which made Uzum's login redirect loop forever.
     */
    static boolean sameSiteCookie(URI uri, java.net.HttpCookie cookie) {
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        String d = cookie.getDomain();
        if (d == null || d.isBlank()) return true;
        d = d.toLowerCase(Locale.ROOT);
        if (d.startsWith(".")) d = d.substring(1);
        return d.contains(".") && (host.equals(d) || host.endsWith("." + d));
    }

    static boolean looksBlocked(byte[] body) {
        if (body == null) return false;
        // Real product pages are large; challenge pages are small. Only scan the head to stay cheap.
        int n = Math.min(body.length, 16 * 1024);
        String head = new String(body, 0, n, StandardCharsets.UTF_8);
        return body.length < 60_000 && CAPTCHA.matcher(head).find();
    }

    static byte[] readCapped(InputStream in, int max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(max, 64 * 1024));
        byte[] buf = new byte[16 * 1024];
        int total = 0;
        int r;
        while ((r = in.read(buf)) != -1) {
            total += r;
            if (total > max) throw new TooLargeException();
            out.write(buf, 0, r);
        }
        return out.toByteArray();
    }

    private static void closeQuietly(InputStream in) {
        try { in.close(); } catch (IOException ignored) { /* ignore */ }
    }

    static final class TooLargeException extends IOException {
        TooLargeException() { super("too large"); }
    }

    /** Caps compressed bytes too, so a gzip bomb cannot make us download forever. */
    static final class CappedInputStream extends InputStream {
        private final InputStream in;
        private long left;

        CappedInputStream(InputStream in, long max) { this.in = in; this.left = max; }

        @Override public int read() throws IOException {
            if (left <= 0) throw new TooLargeException();
            int b = in.read();
            if (b >= 0) left--;
            return b;
        }

        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (left <= 0) throw new TooLargeException();
            int r = in.read(b, off, (int) Math.min(len, left));
            if (r > 0) left -= r;
            return r;
        }

        @Override public void close() throws IOException { in.close(); }
    }
}
