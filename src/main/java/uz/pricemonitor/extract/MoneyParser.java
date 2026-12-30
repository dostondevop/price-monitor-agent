package uz.pricemonitor.extract;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses Uzbek/Russian price text: "3 999 000 so'm", "3.999.000 сум", "4 299 000 soʻm", "UZS 1,250,000",
 * NBSP / narrow NBSP thousands separators. Never returns zero for missing input.
 */
public final class MoneyParser {

    public record Hit(BigDecimal amount, String currency, int start, int end, String raw) {}

    private static final String NUM = "(\\d{1,3}(?:[ .,'’](?:\\d{3}))+|\\d+)(?:[.,](\\d{1,2}))?(?![\\d])";
    private static final String CUR = "(so['ʻ‘’`ʼ]?m|sum|сум|сўм|uzs|usd|eur|rub|руб\\.?|₽|\\$|€|у\\.?е\\.?|y\\.?e\\.?)";
    private static final Pattern AFTER = Pattern.compile("(?iu)" + NUM + "\\s?" + CUR + "?");
    private static final Pattern BEFORE = Pattern.compile("(?iu)(\\$|usd|uzs|€)\\s?" + NUM);

    private MoneyParser() {}

    public static String normalizeSpaces(String s) {
        if (s == null) return "";
        return s.replace(' ', ' ').replace(' ', ' ').replace(' ', ' ').replace(' ', ' ')
                .replace('​', ' ').replaceAll("[ \\t]+", " ");
    }

    /** Maps a currency token to ISO 4217, or "UNKNOWN". */
    public static String currencyOf(String token) {
        if (token == null || token.isBlank()) return "UNKNOWN";
        String t = token.toLowerCase(Locale.ROOT).replace(".", "");
        if (t.startsWith("so") || t.equals("sum") || t.equals("сум") || t.equals("сўм") || t.equals("uzs")) return "UZS";
        if (t.equals("usd") || t.equals("$") || t.equals("уе") || t.equals("ye")) return "USD";
        if (t.equals("eur") || t.equals("€")) return "EUR";
        if (t.startsWith("руб") || t.equals("rub") || t.equals("₽")) return "RUB";
        return "UNKNOWN";
    }

    /** Parses a bare numeric string such as "3999000", "3 999 000", "3999000.00", "1,250,000". */
    public static Optional<BigDecimal> parseNumber(String s) {
        if (s == null) return Optional.empty();
        String t = normalizeSpaces(s).trim();
        Matcher m = Pattern.compile(NUM).matcher(t);
        if (!m.find()) return Optional.empty();
        return Optional.ofNullable(toDecimal(m.group(1), m.group(2)));
    }

    /** All money-looking amounts in the text. Hits without a currency token get "UNKNOWN". */
    public static List<Hit> findAll(String text) {
        List<Hit> hits = new ArrayList<>();
        if (text == null || text.isEmpty()) return hits;
        String t = normalizeSpaces(text);
        Matcher b = BEFORE.matcher(t);
        List<int[]> taken = new ArrayList<>();
        while (b.find()) {
            BigDecimal v = toDecimal(b.group(2), b.group(3));
            if (v != null && v.signum() > 0) {
                hits.add(new Hit(v, currencyOf(b.group(1)), b.start(), b.end(), b.group()));
                taken.add(new int[]{b.start(), b.end()});
            }
        }
        Matcher m = AFTER.matcher(t);
        while (m.find()) {
            int s = m.start();
            boolean overlap = taken.stream().anyMatch(r -> s >= r[0] && s < r[1]);
            if (overlap) continue;
            BigDecimal v = toDecimal(m.group(1), m.group(2));
            if (v == null || v.signum() <= 0) continue;
            hits.add(new Hit(v, currencyOf(m.group(3)), m.start(), m.end(), m.group().trim()));
        }
        hits.sort((x, y) -> Integer.compare(x.start(), y.start()));
        return hits;
    }

    /** First amount that carries a currency token; otherwise the first plausible amount (currency UNKNOWN). */
    public static Optional<Hit> parse(String text) {
        List<Hit> hits = findAll(text);
        for (Hit h : hits) if (!h.currency().equals("UNKNOWN")) return Optional.of(h);
        for (Hit h : hits) if (h.amount().compareTo(BigDecimal.valueOf(100)) >= 0) return Optional.of(h);
        return Optional.empty();
    }

    private static BigDecimal toDecimal(String intPart, String frac) {
        if (intPart == null) return null;
        String digits = intPart.replaceAll("[ .,'’]", "");
        if (digits.isEmpty() || digits.length() > 15) return null;
        try {
            BigDecimal v = new BigDecimal(digits);
            if (frac != null && !frac.isEmpty()) v = v.add(new BigDecimal("0." + frac));
            return v.stripTrailingZeros().scale() < 0 ? v.setScale(0) : v.stripTrailingZeros();
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** JSON values: numbers or strings like "3999000.00". */
    public static Optional<BigDecimal> fromJson(String value) {
        if (value == null || value.isBlank()) return Optional.empty();
        String v = value.trim();
        try {
            BigDecimal d = new BigDecimal(v);
            if (d.signum() <= 0) return Optional.empty();
            d = d.stripTrailingZeros();
            return Optional.of(d.scale() < 0 ? d.setScale(0) : d);
        } catch (NumberFormatException e) {
            return parseNumber(v).filter(d -> d.signum() > 0);
        }
    }
}
