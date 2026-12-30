package uz.pricemonitor.fetch;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

public record FetchResult(Status status, int httpStatus, String finalUrl, byte[] body, String contentType,
                          String error, long millis) {

    public enum Status { OK, NOT_FOUND, BLOCKED, HTTP_ERROR, TOO_LARGE, UNSAFE, NETWORK, TIMEOUT, RATE_LIMITED_LOCAL }

    public boolean ok() { return status == Status.OK; }

    public String text() {
        if (body == null) return "";
        Charset cs = StandardCharsets.UTF_8;
        if (contentType != null) {
            String ct = contentType.toLowerCase(Locale.ROOT);
            int i = ct.indexOf("charset=");
            if (i >= 0) {
                String name = ct.substring(i + 8).split("[;\\s]")[0].replace("\"", "");
                try { cs = Charset.forName(name); } catch (Exception ignored) { /* keep utf-8 */ }
            }
        }
        return new String(body, cs);
    }

    public static FetchResult fail(Status s, String url, String error, long ms) {
        return new FetchResult(s, 0, url, null, null, error, ms);
    }
}
