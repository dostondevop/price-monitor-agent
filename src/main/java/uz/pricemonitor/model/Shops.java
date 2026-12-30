package uz.pricemonitor.model;

import java.util.Locale;
import java.util.Map;

/** Display names for known shops. Unknown domains show the bare domain. */
public final class Shops {
    private static final Map<String, String> NAMES = Map.of(
            "uzum.uz", "Uzum Market",
            "texnomart.uz", "Texnomart",
            "mediapark.uz", "Mediapark",
            "asaxiy.uz", "Asaxiy",
            "olx.uz", "OLX",
            "idea.uz", "Idea",
            "elmakon.uz", "Elmakon",
            "goodzone.uz", "Goodzone",
            "alifshop.uz", "Alif Shop");

    private Shops() {}

    public static String baseDomain(String host) {
        if (host == null) return "";
        String h = host.toLowerCase(Locale.ROOT);
        if (h.startsWith("www.")) h = h.substring(4);
        if (h.startsWith("m.")) h = h.substring(2);
        for (String known : NAMES.keySet()) {
            if (h.equals(known) || h.endsWith("." + known)) return known;
        }
        return h;
    }

    public static String name(String domain) {
        return NAMES.getOrDefault(baseDomain(domain), baseDomain(domain));
    }

    public static String shortName(String domain) {
        String n = name(domain);
        return n.equals("Uzum Market") ? "Uzum" : n;
    }
}
