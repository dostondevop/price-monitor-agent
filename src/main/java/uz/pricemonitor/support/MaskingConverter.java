package uz.pricemonitor.support;

import ch.qos.logback.classic.pattern.MessageConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;

import java.util.regex.Pattern;

/** Logback converter that removes Telegram bot tokens from every log message. */
public class MaskingConverter extends MessageConverter {
    private static final Pattern BOT_URL = Pattern.compile("/bot[^/\\s]+/");
    private static final Pattern TOKEN = Pattern.compile("\\b\\d{6,12}:[A-Za-z0-9_-]{30,}\\b");

    public static String mask(String s) {
        if (s == null || s.isEmpty()) return s;
        String r = BOT_URL.matcher(s).replaceAll("/bot***/");
        return TOKEN.matcher(r).replaceAll("***");
    }

    @Override
    public String convert(ILoggingEvent event) {
        return mask(super.convert(event));
    }
}
