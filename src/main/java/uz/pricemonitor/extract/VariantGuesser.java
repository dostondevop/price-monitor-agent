package uz.pricemonitor.extract;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pulls a short "8/256 GB · Navy" style variant label out of a product title (display only). */
public final class VariantGuesser {
    private static final Pattern MEMORY = Pattern.compile("(?iu)\\b(\\d{1,2})\\s?/\\s?(\\d{2,4})\\s?(gb|гб|tb|тб)?\\b");
    private static final Pattern STORAGE = Pattern.compile("(?iu)\\b(\\d{2,4})\\s?(gb|гб|tb|тб)\\b");
    private static final Map<String, String> COLORS = Map.ofEntries(
            Map.entry("black", "Black"), Map.entry("white", "White"), Map.entry("blue", "Blue"), Map.entry("navy", "Navy"),
            Map.entry("gray", "Gray"), Map.entry("grey", "Gray"), Map.entry("silver", "Silver"), Map.entry("gold", "Gold"),
            Map.entry("green", "Green"), Map.entry("red", "Red"), Map.entry("purple", "Purple"), Map.entry("pink", "Pink"),
            Map.entry("graphite", "Graphite"), Map.entry("titanium", "Titanium"), Map.entry("lavender", "Lavender"),
            Map.entry("черный", "Black"), Map.entry("чёрный", "Black"), Map.entry("белый", "White"), Map.entry("синий", "Blue"),
            Map.entry("серый", "Gray"), Map.entry("серебристый", "Silver"), Map.entry("золотой", "Gold"),
            Map.entry("зеленый", "Green"), Map.entry("зелёный", "Green"), Map.entry("красный", "Red"),
            Map.entry("фиолетовый", "Purple"), Map.entry("розовый", "Pink"), Map.entry("qora", "Black"),
            Map.entry("oq", "White"), Map.entry("ko'k", "Blue"), Map.entry("kulrang", "Gray"));

    private VariantGuesser() {}

    public static String guess(String title) {
        if (title == null) return null;
        List<String> parts = new ArrayList<>();
        Matcher mem = MEMORY.matcher(title);
        if (mem.find()) {
            parts.add(mem.group(1) + "/" + mem.group(2) + " " + unit(mem.group(3)));
        } else {
            Matcher st = STORAGE.matcher(title);
            if (st.find()) parts.add(st.group(1) + " " + unit(st.group(2)));
        }
        String lower = title.toLowerCase(Locale.ROOT);
        for (String w : lower.split("[\\s,()/·|-]+")) {
            String c = COLORS.get(w);
            if (c != null && !parts.contains(c)) { parts.add(c); break; }
        }
        return parts.isEmpty() ? null : String.join(" · ", parts);
    }

    private static String unit(String u) {
        if (u == null) return "GB";
        String l = u.toLowerCase(Locale.ROOT);
        return l.startsWith("t") || l.startsWith("т") ? "TB" : "GB";
    }
}
