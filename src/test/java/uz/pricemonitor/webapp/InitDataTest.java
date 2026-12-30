package uz.pricemonitor.webapp;

import org.junit.jupiter.api.Test;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Mini App launch data: only data signed with the bot's token, for a recent login, identifies the user. */
class InitDataTest {
    private static final String TOKEN = "123456:TEST-token-not-real";
    private static final long NOW = 1_800_000_000L;

    /** Builds initData the way Telegram does (fields URL-encoded, hash over the sorted decoded values). */
    private static String signed(String token, long authDate, long userId) {
        Map<String, String> f = new TreeMap<>();
        f.put("auth_date", String.valueOf(authDate));
        f.put("query_id", "AAHdF6IQAAAAAN0XohDhrOrc");
        f.put("user", "{\"id\":" + userId + ",\"first_name\":\"Test\",\"language_code\":\"en\"}");
        StringBuilder dcs = new StringBuilder();
        f.forEach((k, v) -> dcs.append(dcs.length() == 0 ? "" : "\n").append(k).append('=').append(v));
        byte[] secret = InitData.hmac("WebAppData".getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8));
        String hash = HexFormat.of().formatHex(InitData.hmac(secret, dcs.toString().getBytes(StandardCharsets.UTF_8)));
        StringBuilder q = new StringBuilder();
        f.forEach((k, v) -> q.append(k).append('=').append(URLEncoder.encode(v, StandardCharsets.UTF_8)).append('&'));
        return q.append("hash=").append(hash).toString();
    }

    @Test
    void validDataGivesTheUser() {
        assertEquals(777L, InitData.verify(signed(TOKEN, NOW - 60, 777), TOKEN, NOW, 86_400));
    }

    @Test
    void forgedOrStaleDataIsRejected() {
        assertNull(InitData.verify(signed("999:other-bot", NOW, 777), TOKEN, NOW, 86_400), "signed by another bot");
        String ok = signed(TOKEN, NOW, 777);
        assertNull(InitData.verify(ok.replace("%22id%22%3A777", "%22id%22%3A778"), TOKEN, NOW, 86_400), "user id changed");
        assertNull(InitData.verify(signed(TOKEN, NOW - 90_000, 777), TOKEN, NOW, 86_400), "too old");
        assertNull(InitData.verify(ok.replaceAll("hash=.*", "hash=zz"), TOKEN, NOW, 86_400), "bad hash");
        assertNull(InitData.verify("", TOKEN, NOW, 86_400));
        assertNull(InitData.verify(null, TOKEN, NOW, 86_400));
    }

    @Test
    void imageKeysArePerUserAndDay() {
        assertEquals(InitData.imageKey(TOKEN, 7, 100), InitData.imageKey(TOKEN, 7, 100));
        assertNotEquals(InitData.imageKey(TOKEN, 7, 100), InitData.imageKey(TOKEN, 8, 100));
        assertNotEquals(InitData.imageKey(TOKEN, 7, 100), InitData.imageKey(TOKEN, 7, 101));
    }
}
