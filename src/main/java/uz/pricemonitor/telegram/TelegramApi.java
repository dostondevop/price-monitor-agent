package uz.pricemonitor.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import uz.pricemonitor.config.AppProperties;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Hand-rolled Telegram Bot API client on java.net.http (no Telegram library). The token never reaches logs. */
@Component
public class TelegramApi {
    private static final Logger log = LoggerFactory.getLogger(TelegramApi.class);

    public static final class TelegramException extends Exception {
        public final int code;
        public final Integer retryAfter;
        public final boolean network;

        TelegramException(int code, String description, Integer retryAfter, boolean network) {
            super(description);
            this.code = code;
            this.retryAfter = retryAfter;
            this.network = network;
        }

        public boolean notModified() { return getMessage() != null && getMessage().contains("message is not modified"); }
        public boolean noText() { return getMessage() != null && getMessage().contains("no text in the message"); }
    }

    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient client;
    private final String base;

    public TelegramApi(AppProperties props) {
        String token = props.getTelegram().getToken();
        this.base = "https://api.telegram.org/bot" + (token == null ? "" : token.trim()) + "/";
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).version(HttpClient.Version.HTTP_1_1).build();
    }

    public ObjectMapper json() { return json; }

    public ObjectNode obj() { return json.createObjectNode(); }

    // ------------------------------------------------------------------ core
    public JsonNode call(String method, ObjectNode body, int timeoutSec) throws TelegramException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + method))
                .timeout(Duration.ofSeconds(timeoutSec))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                .build();
        return send(req, method);
    }

    public JsonNode call(String method, ObjectNode body) throws TelegramException {
        return call(method, body, 30);
    }

    private JsonNode send(HttpRequest req, String method) throws TelegramException {
        HttpResponse<String> resp;
        try {
            resp = client.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            log.warn("Telegram {} network error: {}", method, e.toString());
            throw new TelegramException(0, method + ": " + e.getClass().getSimpleName(), null, true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TelegramException(0, "interrupted", null, true);
        }
        JsonNode node;
        try {
            node = json.readTree(resp.body());
        } catch (IOException e) {
            log.warn("Telegram {} returned non-JSON (HTTP {})", method, resp.statusCode());
            throw new TelegramException(resp.statusCode(), method + ": invalid response", null, resp.statusCode() >= 500);
        }
        if (!node.path("ok").asBoolean(false)) {
            int code = node.path("error_code").asInt(resp.statusCode());
            Integer retry = node.path("parameters").has("retry_after") ? node.path("parameters").path("retry_after").asInt() : null;
            String desc = node.path("description").asText("error");
            boolean expected = desc.contains("message is not modified") || desc.contains("no text in the message");
            if (expected) log.info("Telegram {}: {} (handled)", method, desc);
            else log.warn("Telegram {} rejected: {} {}{}", method, code, desc,
                    retry == null ? "" : " (retry after " + retry + " s)");
            throw new TelegramException(code, method + ": " + node.path("description").asText("error"), retry, code >= 500);
        }
        return node.path("result");
    }

    /** Calls and, on 429, waits retry_after (≤30 s) once and retries. For interactive replies. */
    public JsonNode callRetrying(String method, ObjectNode body) throws TelegramException {
        try {
            return call(method, body);
        } catch (TelegramException e) {
            if (e.retryAfter != null && e.retryAfter <= 30) {
                sleep(e.retryAfter * 1000L);
                return call(method, body);
            }
            throw e;
        }
    }

    // ------------------------------------------------------------------ methods
    public JsonNode getUpdates(long offset, int timeoutSec) throws TelegramException {
        ObjectNode b = obj().put("offset", offset).put("timeout", timeoutSec);
        b.putArray("allowed_updates").add("message").add("callback_query");
        return call("getUpdates", b, timeoutSec + 15);
    }

    public long sendMessage(long chatId, String html, ArrayNode keyboard, String previewUrl) throws TelegramException {
        ObjectNode b = obj().put("chat_id", chatId).put("text", html).put("parse_mode", "HTML");
        preview(b, previewUrl);
        if (keyboard != null) b.putObject("reply_markup").set("inline_keyboard", keyboard);
        return callRetrying("sendMessage", b).path("message_id").asLong();
    }

    public long sendMessage(long chatId, String html) throws TelegramException {
        return sendMessage(chatId, html, null, null);
    }

    public void editMessageText(long chatId, long messageId, String html, ArrayNode keyboard, String previewUrl)
            throws TelegramException {
        ObjectNode b = obj().put("chat_id", chatId).put("message_id", messageId).put("text", html).put("parse_mode", "HTML");
        preview(b, previewUrl);
        if (keyboard != null) b.putObject("reply_markup").set("inline_keyboard", keyboard);
        try {
            callRetrying("editMessageText", b);
        } catch (TelegramException e) {
            if (e.notModified()) return;
            if (!e.noText()) throw e;
            // The message is a photo (product card): its text lives in the caption.
            ObjectNode c = obj().put("chat_id", chatId).put("message_id", messageId)
                    .put("caption", Msg.fitCaption(html)).put("parse_mode", "HTML");
            if (keyboard != null) c.putObject("reply_markup").set("inline_keyboard", keyboard);
            try {
                callRetrying("editMessageCaption", c);
            } catch (TelegramException e2) {
                if (!e2.notModified()) throw e2;
            }
        }
    }

    public void editReplyMarkup(long chatId, long messageId, ArrayNode keyboard) throws TelegramException {
        ObjectNode b = obj().put("chat_id", chatId).put("message_id", messageId);
        b.putObject("reply_markup").set("inline_keyboard", keyboard == null ? json.createArrayNode() : keyboard);
        try {
            callRetrying("editMessageReplyMarkup", b);
        } catch (TelegramException e) {
            if (!e.notModified()) throw e;
        }
    }

    public void answerCallback(String id, String text) {
        ObjectNode b = obj().put("callback_query_id", id);
        if (text != null) b.put("text", text);
        try {
            call("answerCallbackQuery", b, 10);
        } catch (TelegramException e) {
            log.info("answerCallbackQuery failed: {}", e.getMessage());
        }
    }

    public void deleteMessage(long chatId, long messageId) {
        try {
            call("deleteMessage", obj().put("chat_id", chatId).put("message_id", messageId), 10);
        } catch (TelegramException e) {
            log.info("deleteMessage failed: {}", e.getMessage());
        }
    }

    public void sendChatAction(long chatId, String action) {
        try {
            call("sendChatAction", obj().put("chat_id", chatId).put("action", action), 10);
        } catch (TelegramException ignored) {
            // cosmetic only
        }
    }

    public void setMyCommands(List<String[]> commands) throws TelegramException {
        ObjectNode b = obj();
        ArrayNode arr = b.putArray("commands");
        for (String[] c : commands) arr.addObject().put("command", c[0]).put("description", c[1]);
        call("setMyCommands", b);
    }

    /** The button left of the message box: opens the Mini App (url) or shows the command list (url null). */
    public void setChatMenuButton(Long chatId, String text, String url) throws TelegramException {
        ObjectNode b = obj();
        if (chatId != null) b.put("chat_id", chatId);
        ObjectNode mb = b.putObject("menu_button");
        if (url == null) mb.put("type", "commands");
        else {
            mb.put("type", "web_app").put("text", text);
            mb.putObject("web_app").put("url", url);
        }
        call("setChatMenuButton", b);
    }

    public long sendPhoto(long chatId, byte[] png, String filename, String caption, ArrayNode keyboard) throws TelegramException {
        return multipart("sendPhoto", chatId, "photo", filename, png, "image/png", caption, keyboard);
    }

    public long sendDocument(long chatId, byte[] data, String filename, String mime, String caption, ArrayNode keyboard)
            throws TelegramException {
        return multipart("sendDocument", chatId, "document", filename, data, mime, caption, keyboard);
    }

    private long multipart(String method, long chatId, String field, String filename, byte[] data, String mime,
                           String caption, ArrayNode keyboard) throws TelegramException {
        String boundary = "pm" + UUID.randomUUID().toString().replace("-", "");
        ByteArrayOutputStream out = new ByteArrayOutputStream(data.length + 4096);
        Map<String, String> fields = new java.util.LinkedHashMap<>();
        fields.put("chat_id", String.valueOf(chatId));
        if (caption != null) {
            fields.put("caption", caption);
            fields.put("parse_mode", "HTML");
        }
        if (keyboard != null) {
            ObjectNode markup = obj();
            markup.set("inline_keyboard", keyboard);
            fields.put("reply_markup", markup.toString());
        }
        try {
            for (Map.Entry<String, String> f : fields.entrySet()) {
                out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + f.getKey() + "\"\r\n"
                        + "Content-Type: text/plain; charset=UTF-8\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                out.write(f.getValue().getBytes(StandardCharsets.UTF_8));
                out.write("\r\n".getBytes(StandardCharsets.UTF_8));
            }
            out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + field + "\"; filename=\""
                    + filename.replace("\"", "") + "\"\r\nContent-Type: " + mime + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            out.write(data);
            out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new TelegramException(0, "multipart build failed", null, false);
        }
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + method))
                .timeout(Duration.ofSeconds(60))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray()))
                .build();
        return send(req, method).path("message_id").asLong();
    }

    private static void preview(ObjectNode b, String previewUrl) {
        ObjectNode lp = b.putObject("link_preview_options");
        if (previewUrl == null) {
            lp.put("is_disabled", true);
        } else {
            lp.put("url", previewUrl).put("prefer_small_media", true).put("show_above_text", false);
        }
    }

    static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
