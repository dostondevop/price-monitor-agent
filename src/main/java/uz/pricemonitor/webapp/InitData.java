package uz.pricemonitor.webapp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

/**
 * Checks Telegram Mini App launch data (Telegram.WebApp.initData), as described in the Bot API "Validating data
 * received via the Mini App": secret = HMAC_SHA256(key "WebAppData", bot token); hash = hex HMAC_SHA256(secret,
 * data-check-string), where the data-check-string is every other field as key=value, sorted by key, joined by "\n".
 * Only Telegram (which knows the bot token) can produce a valid hash, so a valid one proves who the user is.
 */
public final class InitData {
    private static final ObjectMapper JSON = new ObjectMapper();

    private InitData() {}

    /** @return the Telegram user id, or null when the data is missing, forged or older than maxAgeSec */
    public static Long verify(String initData, String botToken, long nowSec, long maxAgeSec) {
        if (initData == null || initData.isBlank() || botToken == null || botToken.isBlank()) return null;
        Map<String, String> fields = new TreeMap<>();
        for (String part : initData.split("&")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            fields.put(URLDecoder.decode(part.substring(0, eq), StandardCharsets.UTF_8),
                    URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8));
        }
        String hash = fields.remove("hash");
        if (hash == null) return null;
        StringBuilder dcs = new StringBuilder();
        for (Map.Entry<String, String> e : fields.entrySet()) {
            if (dcs.length() > 0) dcs.append('\n');
            dcs.append(e.getKey()).append('=').append(e.getValue());
        }
        byte[] secret = hmac("WebAppData".getBytes(StandardCharsets.UTF_8), botToken.getBytes(StandardCharsets.UTF_8));
        byte[] expected = hmac(secret, dcs.toString().getBytes(StandardCharsets.UTF_8));
        byte[] given;
        try {
            given = HexFormat.of().parseHex(hash.toLowerCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (!MessageDigest.isEqual(expected, given)) return null;
        try {
            long authDate = Long.parseLong(fields.getOrDefault("auth_date", "0"));
            if (authDate <= 0 || nowSec - authDate > maxAgeSec || authDate - nowSec > 300) return null;
            JsonNode user = JSON.readTree(fields.getOrDefault("user", "{}"));
            return user.hasNonNull("id") ? user.get("id").asLong() : null;
        } catch (Exception e) {
            return null;
        }
    }

    static byte[] hmac(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Short signed key for image URLs (an <img> cannot send headers): valid for one user and one day. */
    public static String imageKey(String botToken, long userId, long daySerial) {
        byte[] h = hmac(("img:" + botToken).getBytes(StandardCharsets.UTF_8),
                (userId + ":" + daySerial).getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(h, 0, 12);
    }
}
