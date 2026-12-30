package uz.pricemonitor.telegram;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

/**
 * User-facing strings from messages.properties (UTF-8). Placeholders {0}, {1}... are replaced literally,
 * so apostrophes like "so'm" need no escaping. Add messages_uz.properties / messages_ru.properties later.
 */
@Component
public class Msg {
    private final Properties props = new Properties();

    public Msg() {
        try (InputStream in = Msg.class.getResourceAsStream("/messages.properties")) {
            if (in != null) props.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public String t(String key, Object... args) {
        String s = props.getProperty(key, key);
        for (int i = 0; i < args.length; i++) s = s.replace("{" + i + "}", String.valueOf(args[i]));
        return s;
    }

    public static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    /** Photo captions hold at most 1024 visible characters; keep the HTML when it fits, else fall back to plain text. */
    public static String fitCaption(String html) {
        String plain = html.replaceAll("<[^>]+>", "").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&amp;", "&");
        if (plain.length() <= 1024) return html;
        return esc(plain.substring(0, 1020)) + "…";
    }
}
