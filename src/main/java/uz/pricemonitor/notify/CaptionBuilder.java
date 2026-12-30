package uz.pricemonitor.notify;

import uz.pricemonitor.model.Shops;
import uz.pricemonitor.render.Fmt;
import uz.pricemonitor.telegram.Msg;

import java.util.List;

/**
 * Telegram HTML caption (only &lt;b&gt; and &lt;a href&gt;): a bold summary line, then one numbered link per product
 * with old → new price, % and shop. Visible length ≤ 1024 characters.
 */
public final class CaptionBuilder {
    public static final int MAX = 1024;

    private CaptionBuilder() {}

    public static String summary(List<DigestEntry> entries) {
        long cheaper = entries.stream().filter(DigestEntry::drop).count();
        long back = entries.stream().filter(e -> e.backInStock() && !e.drop()).count();
        long cheapest = entries.stream().filter(e -> e.newCheapest() && !e.drop() && !e.backInStock()).count();
        StringBuilder s = new StringBuilder();
        if (cheaper > 0) s.append(cheaper).append(" cheaper");
        if (back > 0) s.append(s.length() > 0 ? " · " : "").append(back).append(" back in stock");
        if (cheapest > 0) s.append(s.length() > 0 ? " · " : "").append(cheapest).append(" new cheapest shop");
        if (s.length() == 0) s.append(entries.size()).append(" updates");
        return s.toString();
    }

    public static String build(List<DigestEntry> entries) {
        StringBuilder html = new StringBuilder();
        int visible = 0;
        String head = "▼ " + summary(entries);
        html.append("<b>").append(Msg.esc(head)).append("</b>\n");
        visible += head.length() + 1;
        int i = 0;
        for (DigestEntry e : entries) {
            i++;
            String[] line = line(i, e);
            int add = 1 + line[0].length() + 1 + line[1].length();
            boolean last = i == entries.size();
            if (visible + add > MAX - (last ? 0 : 40)) {
                html.append("\n…and ").append(entries.size() - i + 1).append(" more (tap Details)");
                break;
            }
            html.append('\n').append("<a href=\"").append(Msg.esc(e.product().normalizedUrl)).append("\">")
                    .append(Msg.esc(line[0])).append("</a>\n").append(Msg.esc(line[1]));
            visible += add;
        }
        return html.toString();
    }

    /** {link text, detail line} */
    static String[] line(int n, DigestEntry e) {
        String title = shorten(e.product().title, 42);
        String shop = Shops.shortName(e.product().domain);
        String unit = Fmt.unit(e.product().currency);
        if (e.drop()) {
            return new String[]{n + ". " + title,
                    "   " + Fmt.text(e.oldPrice()) + " → " + Fmt.text(e.newPrice()) + " " + unit + " ("
                            + Fmt.dropPct(e.dropPercent()) + ") · " + shop};
        }
        if (e.backInStock()) {
            return new String[]{n + ". " + title + " — back in stock",
                    "   " + Fmt.text(e.newPrice()) + " " + unit + " · " + shop};
        }
        if (e.newCheapest()) {
            return new String[]{n + ". " + title + " — now cheapest at " + shop,
                    "   " + Fmt.text(e.newPrice()) + " " + unit + (e.oldPrice() != null ? " (was " + Fmt.text(e.oldPrice()) + " elsewhere)" : "")};
        }
        return new String[]{n + ". " + title + " — nasiya cheaper",
                "   3-month total " + Fmt.text(e.oldPrice()) + " → " + Fmt.text(e.newPrice()) + " " + unit + " · " + shop};
    }

    static String shorten(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max - 1).stripTrailing() + "…";
    }
}
