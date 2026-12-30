package uz.pricemonitor.extract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import uz.pricemonitor.model.Enums.Availability;
import uz.pricemonitor.model.Enums.CandidateKind;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/** JSON-LD, Open Graph/meta and visible-HTML price extractors (generic, site-independent). */
final class GenericExtractors {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern INSTALLMENT_WORDS = Pattern.compile(
            "(?iu)(\\boy\\b|oyiga|/\\s?oy|мес\\b|месяц|в месяц|nasiya|muddatli|рассроч|installment|[x×]\\s?\\d{1,2}\\b|/\\s?мес)");
    private static final Pattern OLD_CLASS = Pattern.compile("(?i)(old|cross|strike|through|was|prev|compare|regular|before|line-through)");
    private static final Pattern SHIPPING_WORDS = Pattern.compile("(?iu)(yetkazib|доставк|delivery|shipping)");

    private GenericExtractors() {}

    // ------------------------------------------------------------------ JSON-LD
    static void jsonLd(Document doc, Extraction ex, String skuHint) {
        for (Element s : doc.select("script[type=application/ld+json]")) {
            String data = s.data();
            if (data.isBlank() || data.length() > 400_000) continue;
            try {
                walk(JSON.readTree(data), ex, skuHint);
            } catch (Exception ignored) {
                // malformed JSON-LD is common; other extractors still run
            }
        }
    }

    private static void walk(JsonNode n, Extraction ex, String skuHint) {
        if (n == null) return;
        if (n.isArray()) {
            for (JsonNode c : n) walk(c, ex, skuHint);
            return;
        }
        if (!n.isObject()) return;
        if (n.has("@graph")) walk(n.get("@graph"), ex, skuHint);
        if (typeIs(n, "Product") || typeIs(n, "ProductGroup")) {
            product(n, ex, skuHint);
        }
    }

    private static boolean typeIs(JsonNode n, String type) {
        JsonNode t = n.get("@type");
        if (t == null) return false;
        if (t.isArray()) {
            for (JsonNode x : t) if (type.equalsIgnoreCase(x.asText())) return true;
            return false;
        }
        return type.equalsIgnoreCase(t.asText());
    }

    private static void product(JsonNode p, Extraction ex, String skuHint) {
        if (ex.title == null && p.hasNonNull("name")) ex.title = clean(p.get("name").asText());
        if (ex.imageUrl == null) ex.imageUrl = image(p.get("image"));
        for (String g : new String[]{"gtin13", "gtin", "gtin14", "gtin12", "gtin8"}) {
            if (ex.gtin == null && p.hasNonNull(g)) ex.gtin = p.get(g).asText().trim();
        }
        if (ex.mpn == null && p.hasNonNull("mpn")) ex.mpn = p.get("mpn").asText().trim();
        if (ex.brand == null && p.has("brand")) {
            JsonNode b = p.get("brand");
            ex.brand = b.isObject() ? b.path("name").asText(null) : b.asText(null);
        }
        if (p.has("hasVariant")) walk(p.get("hasVariant"), ex, skuHint);
        JsonNode offers = p.get("offers");
        if (offers == null) return;
        // Variant products (ProductGroup.hasVariant): the one matching ?skuId= wins, the others become low-confidence options.
        String sku = p.path("sku").asText("");
        Boolean variantMatch = skuHint == null || sku.isEmpty() ? null : sku.equals(skuHint);
        String variantLabel = Boolean.FALSE.equals(variantMatch) ? clean(p.path("name").asText(null)) : null;
        if (Boolean.TRUE.equals(variantMatch)) {
            if (p.hasNonNull("name")) ex.title = clean(p.get("name").asText());
            String img = image(p.get("image"));
            if (img != null) ex.imageUrl = img;
        }
        List<JsonNode> list = new ArrayList<>();
        if (offers.isArray()) offers.forEach(list::add); else list.add(offers);
        boolean many = list.size() > 1;
        for (JsonNode o : list) offer(o, ex, skuHint, many, variantMatch, variantLabel);
    }

    private static void offer(JsonNode o, Extraction ex, String skuHint, boolean many) {
        offer(o, ex, skuHint, many, null, null);
    }

    private static void offer(JsonNode o, Extraction ex, String skuHint, boolean many, Boolean variantMatch, String variantLabel) {
        if (typeIs(o, "AggregateOffer")) {
            jsonPrice(o.get("lowPrice")).ifPresent(v -> ex.add(new Candidate(0, "AggregateOffer.lowPrice " + v.toPlainString(),
                    v, currency(o), CandidateKind.CASH, "json-ld", 0.72, null)));
            JsonNode inner = o.get("offers");
            if (inner != null) {
                if (inner.isArray()) inner.forEach(x -> offer(x, ex, skuHint, true)); else offer(inner, ex, skuHint, true);
            }
            availability(o, ex);
            return;
        }
        Optional<BigDecimal> price = jsonPrice(o.get("price"));
        if (price.isEmpty() && o.has("priceSpecification")) {
            JsonNode ps = o.get("priceSpecification");
            JsonNode first = ps.isArray() && ps.size() > 0 ? ps.get(0) : ps;
            price = jsonPrice(first.get("price"));
        }
        String label = null;
        if (o.has("seller")) label = o.get("seller").path("name").asText(null);
        double conf = many ? 0.86 : 0.93;
        String sku = o.path("sku").asText("");
        String url = o.path("url").asText("");
        if (Boolean.TRUE.equals(variantMatch) || (skuHint != null && (sku.equals(skuHint) || url.contains("skuId=" + skuHint)))) {
            conf = 0.95;
            if (Boolean.TRUE.equals(variantMatch)) label = null; // the variant you linked; a seller name here only confuses
        } else if (Boolean.FALSE.equals(variantMatch)) {
            conf = 0.45;
            label = variantLabel;
        } else if (skuHint != null && many) {
            conf = 0.8;
        }
        String cur = currency(o);
        if (price.isPresent()) {
            ex.add(new Candidate(0, "Offer.price " + price.get().toPlainString() + " " + cur, price.get(), cur,
                    CandidateKind.CASH, "json-ld", conf, label));
        }
        // priceSpecification: strike-through → OLD_PRICE; other named prices (e.g. "with Uzum card") → OTHER
        JsonNode ps = o.get("priceSpecification");
        if (ps != null && !Boolean.FALSE.equals(variantMatch)) {
            List<JsonNode> specs = new ArrayList<>();
            if (ps.isArray()) ps.forEach(specs::add); else specs.add(ps);
            for (JsonNode s : specs) {
                Optional<BigDecimal> v = jsonPrice(s.get("price"));
                if (v.isEmpty()) continue;
                String name = s.path("name").asText(s.path("description").asText(""));
                if (s.path("priceType").asText("").toLowerCase(Locale.ROOT).contains("strikethrough")) {
                    ex.add(new Candidate(0, "StrikethroughPrice " + v.get().toPlainString(), v.get(), cur,
                            CandidateKind.OLD_PRICE, "json-ld", 0.8, null));
                } else if (price.isEmpty() || v.get().compareTo(price.get()) != 0) {
                    ex.add(new Candidate(0, "PriceSpecification " + name + " " + v.get().toPlainString(), v.get(), cur,
                            CandidateKind.OTHER, "json-ld", 0.6, name.isBlank() ? null : name));
                }
            }
        }
        availability(o, ex);
    }

    private static void availability(JsonNode o, Extraction ex) {
        String a = o.path("availability").asText("").toLowerCase(Locale.ROOT);
        if (a.isEmpty()) return;
        if (a.contains("instock") || a.contains("limitedavailability") || a.contains("onlineonly")) {
            ex.availability = Availability.IN_STOCK;
        } else if ((a.contains("outofstock") || a.contains("soldout") || a.contains("discontinued"))
                && ex.availability != Availability.IN_STOCK) {
            ex.availability = Availability.OUT_OF_STOCK;
        }
    }

    private static String currency(JsonNode o) {
        String c = o.path("priceCurrency").asText("");
        if (c.isBlank()) return "UNKNOWN";
        String iso = MoneyParser.currencyOf(c);
        return iso.equals("UNKNOWN") && c.length() == 3 ? c.toUpperCase(Locale.ROOT) : iso;
    }

    private static Optional<BigDecimal> jsonPrice(JsonNode n) {
        if (n == null || n.isNull()) return Optional.empty();
        return MoneyParser.fromJson(n.asText());
    }

    private static String image(JsonNode n) {
        if (n == null || n.isNull()) return null;
        if (n.isTextual()) return n.asText();
        if (n.isArray() && n.size() > 0) return image(n.get(0));
        if (n.isObject()) {
            if (n.has("url")) return n.get("url").asText();
            if (n.has("contentUrl")) return n.get("contentUrl").asText();
        }
        return null;
    }

    // ------------------------------------------------------------------ meta / Open Graph
    static void meta(Document doc, Extraction ex) {
        String ogTitle = metaContent(doc, "og:title");
        if (ex.imageUrl == null) {
            String img = metaContent(doc, "og:image");
            if (img == null) img = metaContent(doc, "og:image:secure_url");
            if (img == null) img = metaContent(doc, "twitter:image");
            if (img != null) ex.imageUrl = resolve(doc, img);
        }
        if (ex.title == null) {
            Element h1 = doc.selectFirst("h1");
            if (h1 != null && h1.text().length() >= 3 && h1.text().length() <= 200) ex.title = clean(h1.text());
            else if (ogTitle != null) ex.title = clean(ogTitle);
            else if (!doc.title().isBlank()) ex.title = clean(doc.title());
        }
        String amount = firstNonNull(metaContent(doc, "product:price:amount"), metaContent(doc, "og:price:amount"));
        String cur = firstNonNull(metaContent(doc, "product:price:currency"), metaContent(doc, "og:price:currency"));
        if (amount != null) {
            MoneyParser.fromJson(amount).ifPresent(v -> ex.add(new Candidate(0, "meta product:price:amount " + amount, v,
                    cur == null ? "UNKNOWN" : MoneyParser.currencyOf(cur), CandidateKind.CASH, "meta", 0.82, null)));
        }
        Element ip = doc.selectFirst("[itemprop=price]");
        if (ip != null) {
            String v = ip.hasAttr("content") ? ip.attr("content") : ip.text();
            Element ic = doc.selectFirst("[itemprop=priceCurrency]");
            String c = ic == null ? "UNKNOWN" : MoneyParser.currencyOf(ic.hasAttr("content") ? ic.attr("content") : ic.text());
            MoneyParser.fromJson(v).ifPresent(d -> ex.add(new Candidate(0, "itemprop=price " + v, d, c,
                    CandidateKind.CASH, "microdata", 0.8, null)));
        }
        String av = firstNonNull(metaContent(doc, "product:availability"), metaContent(doc, "og:availability"));
        if (av != null && ex.availability == Availability.UNKNOWN) {
            String a = av.toLowerCase(Locale.ROOT).replace(" ", "");
            if (a.contains("instock") || a.equals("available")) ex.availability = Availability.IN_STOCK;
            else if (a.contains("outofstock") || a.contains("oos")) ex.availability = Availability.OUT_OF_STOCK;
        }
    }

    private static String resolve(Document doc, String url) {
        Element tmp = doc.createElement("a").attr("href", url);
        String abs = tmp.absUrl("href");
        return abs.isEmpty() ? url : abs;
    }

    static String metaContent(Document doc, String key) {
        Element e = doc.selectFirst("meta[property=" + key + "], meta[name=" + key + "], meta[itemprop=" + key + "]");
        if (e == null) return null;
        String c = e.attr("content").trim();
        return c.isEmpty() ? null : c;
    }

    // ------------------------------------------------------------------ visible HTML patterns
    static void html(Document doc, Extraction ex) {
        int added = 0;
        for (Element e : doc.select("[class*=price], [class*=Price], [id*=price], [data-price], [class*=cost], [class*=summa]")) {
            if (added >= 10) break;
            String own = e.ownText();
            String text = own.length() >= 3 ? own : e.text();
            if (text.isEmpty() || text.length() > 80) continue;
            Optional<MoneyParser.Hit> hit = MoneyParser.parse(text);
            if (hit.isEmpty() || hit.get().amount().compareTo(BigDecimal.valueOf(1000)) < 0) continue;
            String context = contextText(e);
            CandidateKind kind = classify(e, text, context);
            double conf = hit.get().currency().equals("UNKNOWN") ? 0.4 : 0.55;
            if (kind != CandidateKind.CASH) conf = 0.5;
            ex.add(new Candidate(0, text.trim(), hit.get().amount(), hit.get().currency(), kind, "html", conf, null));
            added++;
        }
    }

    private static String contextText(Element e) {
        // Only a small enclosing block counts as context; a large parent (e.g. <body>) would mix unrelated prices.
        Element p = e.parent();
        if (p == null) return e.text();
        String t = p.text();
        if (t.length() > 120) return e.text();
        long amounts = MoneyParser.findAll(t).stream().filter(h -> h.amount().compareTo(BigDecimal.valueOf(1000)) >= 0).count();
        return amounts > 1 ? e.text() : t; // parent holding several prices is not "this price's" context
    }

    static CandidateKind classify(Element e, String text, String context) {
        if (INSTALLMENT_WORDS.matcher(text).find() || INSTALLMENT_WORDS.matcher(context).find()) {
            return CandidateKind.INSTALLMENT_MONTHLY;
        }
        String tag = e.tagName();
        if (tag.equals("s") || tag.equals("del") || tag.equals("strike") || OLD_CLASS.matcher(e.className()).find()
                || e.attr("style").contains("line-through")) {
            return CandidateKind.OLD_PRICE;
        }
        if (SHIPPING_WORDS.matcher(context).find() && !SHIPPING_WORDS.matcher(e.className()).find()) {
            return CandidateKind.OTHER;
        }
        return CandidateKind.CASH;
    }

    static String clean(String title) {
        if (title == null) return null;
        String t = MoneyParser.normalizeSpaces(title).trim();
        t = t.replaceAll("(?iu)\\s*[|•–—]\\s*(купить|sotib|narx|цена|uzum|asaxiy|mediapark|texnomart|olx).*$", "");
        t = t.replaceAll("(?iu)\\s+(в Ташкенте|купить в Ташкенте|по лучшей цене).*$", "");
        t = t.replaceAll("(?iu)\\s+за\\s+\\d[\\d\\s]*\\s*сум.*$", "");
        t = t.replaceAll("(?iu)^\\s*(купить|sotib oling)\\s+", "");
        return t.length() > 200 ? t.substring(0, 200) : t;
    }

    private static String firstNonNull(String a, String b) { return a != null ? a : b; }
}
