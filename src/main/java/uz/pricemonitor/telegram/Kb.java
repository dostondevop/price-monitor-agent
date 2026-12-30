package uz.pricemonitor.telegram;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;

/** Inline keyboard builder. Callback data is kept short (Telegram limit: 64 bytes). */
public final class Kb {
    private final ArrayNode rows = JsonNodeFactory.instance.arrayNode();
    private ArrayNode current;

    public static Kb create() { return new Kb(); }

    public Kb row() {
        current = rows.addArray();
        return this;
    }

    public Kb cb(String text, String data) {
        if (data.getBytes(StandardCharsets.UTF_8).length > 64) throw new IllegalArgumentException("callback data > 64 bytes");
        ensureRow();
        ObjectNode b = current.addObject();
        b.put("text", text).put("callback_data", data);
        return this;
    }

    public Kb url(String text, String url) {
        ensureRow();
        current.addObject().put("text", text).put("url", url);
        return this;
    }

    /** Button that opens the Mini App inside Telegram (private chats only, https URL only). */
    public Kb webApp(String text, String url) {
        ensureRow();
        ObjectNode b = current.addObject();
        b.put("text", text);
        b.putObject("web_app").put("url", url);
        return this;
    }

    private void ensureRow() {
        if (current == null) row();
    }

    public ArrayNode build() {
        ArrayNode copy = JsonNodeFactory.instance.arrayNode();
        rows.forEach(r -> { if (r.size() > 0) copy.add(r); });
        return copy;
    }
}
