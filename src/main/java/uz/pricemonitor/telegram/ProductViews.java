package uz.pricemonitor.telegram;

import org.springframework.stereotype.Component;
import uz.pricemonitor.compare.GroupService;
import uz.pricemonitor.config.AppProperties;
import uz.pricemonitor.model.Enums.Availability;
import uz.pricemonitor.model.Enums.ObsStatus;
import uz.pricemonitor.model.Product;
import uz.pricemonitor.model.Shops;
import uz.pricemonitor.fetch.UrlTools;
import uz.pricemonitor.notify.RuleText;
import uz.pricemonitor.render.CardItem;
import uz.pricemonitor.render.CardRenderer;
import uz.pricemonitor.render.Fmt;
import uz.pricemonitor.render.PdfWriter;
import uz.pricemonitor.render.ThumbnailService;
import uz.pricemonitor.store.AlertRepo;
import uz.pricemonitor.store.MiscRepo;
import uz.pricemonitor.store.ObservationRepo;
import uz.pricemonitor.store.ObservationRepo.Observation;
import uz.pricemonitor.store.ProductRepo;
import uz.pricemonitor.telegram.TelegramApi.TelegramException;
import uz.pricemonitor.tracking.NasiyaDeal;
import uz.pricemonitor.tracking.TrackingScheduler;

import java.lang.management.ManagementFactory;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** Product list, product card (text + image), history, comparison, status and CSV export. */
@Component
public class ProductViews {
    private static final int PER_PAGE = 8;
    private static final long DAY = 86_400_000L;
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DM = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH);
    private static final DateTimeFormatter DMHM = DateTimeFormatter.ofPattern("dd MMM HH:mm", Locale.ENGLISH);
    private static final String BARS = "▁▂▃▄▅▆▇█";

    private final ProductRepo products;
    private final ObservationRepo observations;
    private final AlertRepo alerts;
    private final MiscRepo misc;
    private final TelegramApi tg;
    private final Msg msg;
    private final ThumbnailService thumbs;
    private final AppProperties props;
    private final TrackingScheduler scheduler;
    private final uz.pricemonitor.webapp.WebAppUrl webAppUrl;
    private final CardRenderer renderer = new CardRenderer();
    private final long startedAt = System.currentTimeMillis();

    public ProductViews(ProductRepo products, ObservationRepo observations, AlertRepo alerts, MiscRepo misc, TelegramApi tg,
                        Msg msg, ThumbnailService thumbs, AppProperties props, TrackingScheduler scheduler,
                        uz.pricemonitor.webapp.WebAppUrl webAppUrl) {
        this.webAppUrl = webAppUrl;
        this.products = products;
        this.observations = observations;
        this.alerts = alerts;
        this.misc = misc;
        this.tg = tg;
        this.msg = msg;
        this.thumbs = thumbs;
        this.props = props;
        this.scheduler = scheduler;
    }

    private String time(long ms, DateTimeFormatter f) {
        return ZonedDateTime.ofInstant(Instant.ofEpochMilli(ms), props.zone()).format(f);
    }

    /** /app: a button that opens the Mini App, or why it is not available right now. */
    public void openApp(long user) throws TelegramException {
        Optional<String> u = webAppUrl.get();
        if (u.isEmpty()) { tg.sendMessage(user, msg.t("app_unavailable")); return; }
        tg.sendMessage(user, msg.t("app_open"), Kb.create().webApp("📱 Open Price Monitor", u.get()).build(), null);
    }

    // ------------------------------------------------------------------ shop filter
    /**
     * Shop of a product for filtering: its base domain. The shop list is built from the products themselves, so a
     * product from a new site adds that site to the filter automatically (no list of shops to maintain).
     */
    public static String shopKey(Product p) {
        return Shops.baseDomain(p.domain != null && !p.domain.isBlank() ? p.domain : UrlTools.host(p.normalizedUrl));
    }

    /** Callback-safe id of a shop (Telegram allows 64 bytes of button data): the domain, or a short hash if long. */
    static String shopToken(String key) {
        return key.length() <= 40 ? key : "h" + Integer.toHexString(key.hashCode());
    }

    /** The shop a button token stands for, among this user's shops; null = all shops (or the shop is gone). */
    public String resolveShop(long user, String token) {
        if (token == null || token.isBlank()) return null;
        if (DEALS.equals(token)) return DEALS;
        for (String key : shopCounts(user).keySet()) if (shopToken(key).equals(token)) return key;
        return null;
    }

    /** Shop → number of products, biggest first (ties by name). */
    private java.util.LinkedHashMap<String, Integer> shopCounts(long user) {
        java.util.Map<String, Integer> m = new java.util.HashMap<>();
        for (Product p : products.allByOwner(user)) m.merge(shopKey(p), 1, Integer::sum);
        java.util.LinkedHashMap<String, Integer> out = new java.util.LinkedHashMap<>();
        m.entrySet().stream()
                .sorted(java.util.Map.Entry.<String, Integer>comparingByValue().reversed()
                        .thenComparing(e -> Shops.name(e.getKey()).toLowerCase(Locale.ROOT)))
                .forEach(e -> out.put(e.getKey(), e.getValue()));
        return out;
    }

    /**
     * Pseudo-shop for the "Nasiya deals" section: products whose 3-month nasiya costs the cash price or at most
     * nasiya-deal-max-markup-percent more (the same rule as the 💳 deal messages). No real domain lacks a dot, so it
     * never clashes with a shop.
     */
    public static final String DEALS = "deals";

    /** Markup of a product's 3-month nasiya over cash when it is a good deal right now (in stock), else null. */
    private BigDecimal dealMarkup(Product p) {
        if (p.availability == Availability.OUT_OF_STOCK || !p.enabled) return null;
        Boolean deal = NasiyaDeal.isDeal(p.lastPrice, p.nasiya3mMonthly, p.nasiya3mTotal, props.getNasiyaDealMaxMarkupPercent());
        if (!Boolean.TRUE.equals(deal)) return null;
        return NasiyaDeal.markupPercent(p.lastPrice, NasiyaDeal.total(p.nasiya3mMonthly, p.nasiya3mTotal));
    }

    private String maxMarkupText() {
        return BigDecimal.valueOf(props.getNasiyaDealMaxMarkupPercent()).stripTrailingZeros().toPlainString();
    }

    private static String scopeName(String shop) {
        return shop == null ? "Your products" : DEALS.equals(shop) ? "Nasiya deals" : Shops.name(shop);
    }

    /** Text after a product line in the deals list: "💳 0% nasiya" or "💳 +3.3% nasiya". */
    private String dealTag(Product p) {
        BigDecimal m = dealMarkup(p);
        if (m == null) return "";
        return " · 💳 " + (NasiyaDeal.isZero(m) ? "0%" : "+" + m.stripTrailingZeros().toPlainString() + "%") + " nasiya";
    }

    // ------------------------------------------------------------------ sort order
    /** List orders, chosen per user with ↕️ Sort and kept until changed. ID_DESC (newest first) is the default. */
    public enum Sort {
        ID_DESC("🆕 Newest first (ID ↓)", "ID ↓"),
        ID_ASC("🕰 Oldest first (ID ↑)", "ID ↑"),
        PRICE_ASC("💰 Price: low → high", "price ↑"),
        PRICE_DESC("💰 Price: high → low", "price ↓"),
        NAME_ASC("🔤 Name: A → Z", "name A→Z"),
        NAME_DESC("🔤 Name: Z → A", "name Z→A");

        public final String label;
        public final String shortLabel;

        Sort(String label, String shortLabel) {
            this.label = label;
            this.shortLabel = shortLabel;
        }

        static Sort parse(String s) {
            if (s == null) return null;
            for (Sort x : values()) if (x.name().equalsIgnoreCase(s)) return x;
            return null;
        }

        /** Products without a price (or name) always go last, whatever the direction. */
        Comparator<Product> comparator() {
            Comparator<Product> byId = Comparator.comparingLong(p -> p.id);
            Comparator<String> names = Comparator.nullsLast(Comparator.comparing(
                    (String t) -> t.strip().toLowerCase(Locale.ROOT)));
            return switch (this) {
                case ID_DESC -> byId.reversed();
                case ID_ASC -> byId;
                case PRICE_ASC -> Comparator.comparing((Product p) -> p.lastPrice, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(byId.reversed());
                case PRICE_DESC -> Comparator.comparing((Product p) -> p.lastPrice,
                        Comparator.nullsLast(Comparator.<BigDecimal>reverseOrder())).thenComparing(byId.reversed());
                case NAME_ASC -> Comparator.comparing((Product p) -> p.title, names).thenComparing(byId.reversed());
                case NAME_DESC -> Comparator.comparing((Product p) -> p.title,
                        Comparator.nullsLast(Comparator.comparing((String t) -> t.strip().toLowerCase(Locale.ROOT)).reversed()))
                        .thenComparing(byId.reversed());
            };
        }
    }

    /** "  ·  sorted by price ↑" on list pictures and PDF pages; nothing for the default order. */
    private String sortNote(long user) {
        Sort s = sortOf(user);
        return s == Sort.ID_DESC ? "" : "  ·  sorted by " + s.shortLabel;
    }

    /** The user's chosen order; ID_DESC when never chosen. */
    public Sort sortOf(long user) {
        Sort s = Sort.parse(misc.setting("sort:" + user).orElse(null));
        return s == null ? Sort.ID_DESC : s;
    }

    public void setSort(long user, Sort sort) {
        if (sort == Sort.ID_DESC) misc.deleteSetting("sort:" + user);
        else misc.putSetting("sort:" + user, sort.name());
    }

    /** Sort menu; the chosen order applies to the text list, the picture list and the PDF (all shops and sections). */
    public void sortMenu(long user, String shop, Long editMessageId) throws TelegramException {
        Sort cur = sortOf(user);
        Kb kb = Kb.create();
        for (Sort s : Sort.values()) kb.row().cb((s == cur ? "✅ " : "") + s.label, "ss:" + s.name() + suffix(shop));
        kb.row().cb("◀ Back to the list", "pl:0" + suffix(shop));
        String text = msg.t("sort_title", cur.label);
        if (editMessageId != null) tg.editMessageText(user, editMessageId, text, kb.build(), null);
        else tg.sendMessage(user, text, kb.build(), null);
    }

    /** /sort [price|price desc|name|name desc|id|id asc|new|old]: sets the order directly, or opens the menu. */
    public void sortCommand(long user, String arg) throws TelegramException {
        String a = arg == null ? "" : arg.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        boolean desc = a.contains("desc") || a.contains("high") || a.contains("z-a") || a.contains("↓");
        Sort s = a.isEmpty() ? null
                : a.startsWith("price") || a.startsWith("cheap") ? (desc ? Sort.PRICE_DESC : Sort.PRICE_ASC)
                : a.startsWith("expens") ? Sort.PRICE_DESC
                : a.startsWith("name") || a.startsWith("title") || a.startsWith("abc") ? (desc ? Sort.NAME_DESC : Sort.NAME_ASC)
                : a.startsWith("old") ? Sort.ID_ASC
                : a.startsWith("new") || a.startsWith("default") ? Sort.ID_DESC
                : a.startsWith("id") ? (a.contains("asc") || a.contains("↑") ? Sort.ID_ASC : Sort.ID_DESC)
                : null;
        if (s == null) { sortMenu(user, null, null); return; }
        setSort(user, s);
        list(user, 0, null, null);
    }

    /**
     * Products of one shop (or all when shop is null) in the user's chosen order (newest first by default). The deals
     * section keeps cheapest-nasiya first (0% on top) unless the user picked another order.
     */
    private List<Product> scoped(long user, String shop) {
        Sort sort = sortOf(user);
        List<Product> all = new ArrayList<>(products.allByOwner(user));
        List<Product> out;
        if (shop == null) out = all;
        else if (DEALS.equals(shop)) {
            out = new ArrayList<>(all.stream().filter(p -> dealMarkup(p) != null).toList());
            if (sort == Sort.ID_DESC) {
                out.sort(Comparator.comparing(this::dealMarkup).thenComparing(Sort.ID_DESC.comparator()));
                return out;
            }
        } else out = new ArrayList<>(all.stream().filter(p -> shop.equals(shopKey(p))).toList());
        out.sort(sort.comparator());
        return out;
    }

    /** "💳 Nasiya deals" section (/deals). */
    public void deals(long user, Long editMessageId) throws TelegramException {
        list(user, 0, editMessageId, DEALS);
    }

    private void noDeals(long user, Long editMessageId) throws TelegramException {
        String text = msg.t("deals_empty", maxMarkupText());
        var kb = Kb.create().cb("📦 All products", "pl:0").cb("🏪 By shop", "sh").build();
        if (editMessageId != null) tg.editMessageText(user, editMessageId, text, kb, null);
        else tg.sendMessage(user, text, kb, null);
    }

    private static String suffix(String shop) { return shop == null ? "" : ":" + shopToken(shop); }

    /** "🏪 By shop" menu: one button per shop the user tracks, with counts. */
    public void shops(long user, Long editMessageId) throws TelegramException {
        java.util.LinkedHashMap<String, Integer> counts = shopCounts(user);
        if (counts.isEmpty()) {
            if (editMessageId != null) tg.editMessageText(user, editMessageId, msg.t("products_empty"), null, null);
            else tg.sendMessage(user, msg.t("products_empty"));
            return;
        }
        int total = counts.values().stream().mapToInt(Integer::intValue).sum();
        Kb kb = Kb.create();
        for (var e : counts.entrySet()) {
            kb.row().cb("🏪 " + Shops.name(e.getKey()) + " · " + e.getValue(), "pl:0:" + shopToken(e.getKey()));
        }
        long deals = products.allByOwner(user).stream().filter(p -> dealMarkup(p) != null).count();
        kb.row().cb("💳 Nasiya deals · " + deals, "pl:0:" + DEALS);
        kb.row().cb("📦 All shops · " + total, "pl:0");
        String text = msg.t("shops_title", counts.size());
        if (editMessageId != null) tg.editMessageText(user, editMessageId, text, kb.build(), null);
        else tg.sendMessage(user, text, kb.build(), null);
    }

    /** /shop [name]: with a name (e.g. "mcosmetic", "uzum") opens that shop's list directly, else the menu. */
    public void shopCommand(long user, String query) throws TelegramException {
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (!q.isEmpty()) {
            List<String> hits = shopCounts(user).keySet().stream()
                    .filter(k -> k.toLowerCase(Locale.ROOT).contains(q) || Shops.name(k).toLowerCase(Locale.ROOT).contains(q))
                    .toList();
            if (hits.size() == 1) { list(user, 0, null, hits.get(0)); return; }
        }
        shops(user, null);
    }

    // ------------------------------------------------------------------ list
    public void list(long user, int page, Long editMessageId) throws TelegramException {
        list(user, page, editMessageId, null);
    }

    public void list(long user, int page, Long editMessageId, String shop) throws TelegramException {
        List<Product> scope = scoped(user, shop);
        int total = scope.size();
        if (total == 0) {
            if (DEALS.equals(shop)) { noDeals(user, editMessageId); return; }
            if (shop != null) { shops(user, editMessageId); return; } // that shop has no products any more
            if (editMessageId != null) tg.editMessageText(user, editMessageId, msg.t("products_empty"), null, null);
            else tg.sendMessage(user, msg.t("products_empty"));
            return;
        }
        boolean dealsView = DEALS.equals(shop);
        int pages = (total + PER_PAGE - 1) / PER_PAGE;
        page = Math.max(0, Math.min(page, pages - 1));
        List<Product> ps = scope.subList(page * PER_PAGE, Math.min(total, (page + 1) * PER_PAGE));
        StringBuilder sb = new StringBuilder(shop == null ? msg.t("products_title", total, page + 1, pages)
                : dealsView ? msg.t("deals_title", total, page + 1, pages,
                        maxMarkupText())
                : msg.t("shop_products_title", Msg.esc(Shops.name(shop)), total, page + 1, pages)).append('\n');
        Kb kb = Kb.create();
        for (Product p : ps) {
            String state = !p.enabled ? "⏸" : p.failCount > 0 ? "⚠️" : p.availability == Availability.OUT_OF_STOCK ? "⛔" : "🟢";
            sb.append('\n').append(state).append(" <b>#").append(p.id).append("</b> ")
                    .append("<a href=\"").append(Msg.esc(p.normalizedUrl)).append("\">")
                    .append(Msg.esc(shorten(p.title, 40))).append("</a>\n     ")
                    .append(p.lastPrice == null ? "—" : Fmt.text(p.lastPrice) + " " + Fmt.unit(p.currency))
                    .append(" · ").append(Msg.esc(p.shopName()));
            if (dealsView) {
                sb.append("\n     💳 ").append(Fmt.text(p.nasiya3mMonthly)).append(" × 3 = ")
                        .append(Fmt.text(NasiyaDeal.total(p.nasiya3mMonthly, p.nasiya3mTotal))).append(dealTag(p).replace(" · 💳", ""));
            }
            kb.row().cb(state + " #" + p.id + " " + shorten(p.title, 22) + " · " + (p.lastPrice == null ? "—" : Fmt.text(p.lastPrice)),
                    "pp:" + p.id);
        }
        String sx = suffix(shop);
        kb.row();
        if (page > 0) kb.cb("◀ Prev", "pl:" + (page - 1) + sx);
        if (page < pages - 1) kb.cb("Next ▶", "pl:" + (page + 1) + sx);
        kb.row().cb("🖼 As image", "li:" + (page * PER_PAGE / CardRenderer.LIST_MAX) + sx).cb("📄 PDF", "lp" + sx);
        kb.row().cb("↕️ Sort: " + sortOf(user).shortLabel, "sm" + sx);
        webAppUrl.get().ifPresent(u -> kb.webApp("📱 Open app", u));
        kb.row().cb("🏪 By shop", "sh");
        if (!dealsView) kb.cb("💳 Deals", "pl:0:" + DEALS);
        if (shop != null) kb.cb("📦 All", "pl:0");
        if (editMessageId != null) tg.editMessageText(user, editMessageId, sb.toString(), kb.build(), null);
        else tg.sendMessage(user, sb.toString(), kb.build(), null);
    }

    /**
     * One product as a fully detailed card row: photo, price, nasiya, stock, lowest-in-30-days, and the price when
     * tracking started as oldPrice (the row shows the change since then). Used by every list-style image.
     */
    private CardItem detailedItem(Product p, long now) {
        BigDecimal min = observations.minOkSince(p.id, now - 30 * DAY);
        BigDecimal max = observations.maxOkSince(p.id, now - 30 * DAY);
        boolean lowest = min != null && max != null && p.lastPrice != null && p.lastPrice.compareTo(min) <= 0 && max.compareTo(min) > 0;
        BigDecimal added = observations.firstOk(p.id)
                .filter(o -> p.currency == null || o.currency() == null || p.currency.equals(o.currency()))
                .map(Observation::amount).orElse(null);
        return new CardItem(p.id, p.title, p.variantLabel, p.shopName(), p.normalizedUrl, thumbs.get(p.imageUrl), added,
                p.lastPrice, p.currency, p.nasiya3mMonthly, lowest, null, false, false, p.availability == Availability.OUT_OF_STOCK);
    }

    // ------------------------------------------------------------------ list as one image (notify thread)
    public void listImage(long user, int page) throws TelegramException {
        listImage(user, page, null);
    }

    public void listImage(long user, int page, String shop) throws TelegramException {
        List<Product> scope = scoped(user, shop);
        int total = scope.size();
        if (total == 0) {
            if (DEALS.equals(shop)) noDeals(user, null);
            else if (shop != null) shops(user, null);
            else tg.sendMessage(user, msg.t("products_empty"));
            return;
        }
        int per = CardRenderer.LIST_MAX;
        int pages = (total + per - 1) / per;
        page = Math.max(0, Math.min(page, pages - 1));
        tg.sendChatAction(user, "upload_photo");
        long now = System.currentTimeMillis();
        List<Product> ps = scope.subList(page * per, Math.min(total, (page + 1) * per));
        List<CardRenderer.ListRow> rows = new ArrayList<>();
        String heading = scopeName(shop);
        boolean dealsView = DEALS.equals(shop);
        StringBuilder cap = new StringBuilder((shop == null ? "<b>📦 Your products</b> · "
                : (dealsView ? "<b>💳 " : "<b>🏪 ") + Msg.esc(heading) + "</b> · ")
                + total + (pages > 1 ? " · page " + (page + 1) + "/" + pages : ""));
        Kb kb = Kb.create();
        int active = 0;
        for (int i = 0; i < ps.size(); i++) {
            Product p = ps.get(i);
            if (p.enabled) active++;
            CardRenderer.ListStatus st = !p.enabled ? CardRenderer.ListStatus.PAUSED
                    : p.failCount > 0 ? CardRenderer.ListStatus.FAILING
                    : p.availability == Availability.OUT_OF_STOCK ? CardRenderer.ListStatus.OUT_OF_STOCK
                    : CardRenderer.ListStatus.TRACKING;
            CardItem it = detailedItem(p, now);
            BigDecimal added = it.oldPrice();
            rows.add(new CardRenderer.ListRow(it, st, p.lastCheckedAt == null ? null : time(p.lastCheckedAt, HM)));
            String unit = Fmt.unit(p.currency);
            cap.append("\n<b>#").append(p.id).append("</b> <a href=\"").append(Msg.esc(p.normalizedUrl)).append("\">")
                    .append(Msg.esc(shorten(p.title, 38))).append("</a>\n     ");
            if (added != null && p.lastPrice != null && added.compareTo(p.lastPrice) != 0) {
                cap.append(Fmt.text(added)).append(" → ");
            }
            cap.append(p.lastPrice == null ? "—" : Fmt.text(p.lastPrice) + " " + unit).append(" · ").append(Msg.esc(p.shopName()));
            if (dealsView) cap.append(dealTag(p));
            if (i % 5 == 0) kb.row();
            kb.cb("#" + p.id, "pp:" + p.id);
        }
        String sx = suffix(shop);
        kb.row();
        if (page > 0) kb.cb("◀ Prev", "li:" + (page - 1) + sx);
        if (page < pages - 1) kb.cb("Next ▶", "li:" + (page + 1) + sx);
        kb.row().cb("📋 Text list", "pl:" + (page * per / PER_PAGE) + sx).cb(shop == null ? "📄 PDF of all" : "📄 PDF", "lp" + sx);
        kb.row().cb("↕️ Sort: " + sortOf(user).shortLabel, "sm" + sx);
        webAppUrl.get().ifPresent(u -> kb.webApp("📱 Open app", u));
        kb.row().cb("🏪 By shop", "sh");
        if (!dealsView) kb.cb("💳 Deals", "li:0:" + DEALS);
        if (shop != null) kb.cb("📦 All", "li:0");
        String sub = total + (total == 1 ? " product" : " products") + "  ·  "
                + (pages > 1 ? "page " + (page + 1) + " of " + pages + "  ·  " : "")
                + (dealsView ? "3-month nasiya ≤ cash +" + maxMarkupText() + "%"
                : "change since added") + sortNote(user) + "  ·  " + time(now, DMHM);
        byte[] png = renderer.productList(heading, sub, rows,
                new CardRenderer.Footer("Price Monitor  ·  checked 24/7", "Tap a number below to open a product"));
        tg.sendPhoto(user, png, "products-" + (page + 1) + ".png", Msg.fitCaption(cap.toString()), kb.build());
    }

    // ------------------------------------------------------------------ all products as one PDF (notify thread)
    /** Same pages as /list (7 detailed rows each), one page per card; tapping a row in the PDF opens the product. */
    public void listPdf(long user) throws TelegramException {
        listPdf(user, null);
    }

    public void listPdf(long user, String shop) throws TelegramException {
        List<Product> scope = scoped(user, shop);
        int total = scope.size();
        if (total == 0) {
            if (DEALS.equals(shop)) noDeals(user, null);
            else if (shop != null) shops(user, null);
            else tg.sendMessage(user, msg.t("products_empty"));
            return;
        }
        tg.sendChatAction(user, "upload_document");
        int per = CardRenderer.LIST_MAX;
        int pages = (total + per - 1) / per;
        long now = System.currentTimeMillis();
        String heading = scopeName(shop);
        PdfWriter pdf = new PdfWriter("Price Monitor - " + (shop == null ? "your products" : heading));
        int cheaper = 0, dearer = 0, soldOut = 0;
        for (int page = 0; page < pages; page++) {
            List<Product> ps = scope.subList(page * per, Math.min(total, (page + 1) * per));
            List<CardRenderer.ListRow> rows = new ArrayList<>();
            List<PdfWriter.Link> links = new ArrayList<>();
            for (int i = 0; i < ps.size(); i++) {
                Product p = ps.get(i);
                CardRenderer.ListStatus st = !p.enabled ? CardRenderer.ListStatus.PAUSED
                        : p.failCount > 0 ? CardRenderer.ListStatus.FAILING
                        : p.availability == Availability.OUT_OF_STOCK ? CardRenderer.ListStatus.OUT_OF_STOCK
                        : CardRenderer.ListStatus.TRACKING;
                CardItem it = detailedItem(p, now);
                if (it.oldPrice() != null && p.lastPrice != null) {
                    int c = p.lastPrice.compareTo(it.oldPrice());
                    if (c < 0) cheaper++; else if (c > 0) dearer++;
                }
                if (p.availability == Availability.OUT_OF_STOCK) soldOut++;
                rows.add(new CardRenderer.ListRow(it, st, p.lastCheckedAt == null ? null : time(p.lastCheckedAt, HM)));
                links.add(CardRenderer.listRowLink(i, p.normalizedUrl));
            }
            String sub = total + (total == 1 ? " product" : " products") + "  ·  "
                    + (pages > 1 ? "page " + (page + 1) + " of " + pages + "  ·  " : "") + "change since added" + sortNote(user) + "  ·  " + time(now, DMHM);
            pdf.addPage(renderer.productListImage(heading, sub, rows,
                    new CardRenderer.Footer("Price Monitor  ·  checked 24/7", "Tap a product to open it in the shop")), links);
        }
        byte[] file = pdf.finish();
        String name = "products-" + (shop == null ? "" : shop.replaceAll("[^A-Za-z0-9.-]", "_") + "-")
                + time(now, DateTimeFormatter.ofPattern("yyyy-MM-dd")) + ".pdf";
        String cap = (shop == null ? "<b>📄 All your products</b> · " : "<b>📄 " + Msg.esc(heading) + "</b> · ") + total + " on " + pages + (pages == 1 ? " page" : " pages")
                + "\n🟢 " + cheaper + " cheaper · 🟠 " + dearer + " dearer since added"
                + (soldOut > 0 ? " · ⛔ " + soldOut + " sold out" : "")
                + "\nTap a product in the PDF to open it in the shop.";
        tg.sendDocument(user, file, name, "application/pdf", cap, null);
    }

    // ------------------------------------------------------------------ text card (edited in place)
    public void card(long user, long id, Long editMessageId) throws TelegramException {
        Optional<Product> op = products.find(id, user);
        if (op.isEmpty()) { tg.sendMessage(user, msg.t("not_found")); return; }
        Product p = op.get();
        String unit = Fmt.unit(p.currency);
        long now = System.currentTimeMillis();
        BigDecimal min = observations.minOkSince(p.id, now - 30 * DAY);
        BigDecimal max = observations.maxOkSince(p.id, now - 30 * DAY);
        StringBuilder sb = new StringBuilder();
        sb.append("<b>#").append(p.id).append(" <a href=\"").append(Msg.esc(p.normalizedUrl)).append("\">")
                .append(Msg.esc(p.title)).append("</a></b>\n");
        if (p.variantLabel != null) sb.append(Msg.esc(p.variantLabel)).append('\n');
        sb.append("🏪 ").append(Msg.esc(p.shopName())).append(" · ").append(switch (p.availability) {
            case IN_STOCK -> "✅ In stock";
            case OUT_OF_STOCK -> "⛔ Out of stock";
            default -> "Availability unknown";
        }).append('\n');
        sb.append("💰 <b>").append(p.lastPrice == null ? "—" : Fmt.text(p.lastPrice) + " " + unit).append("</b>\n");
        sb.append("💳 Nasiya 3 oy: ").append(p.nasiya3mMonthly == null ? "—" : Fmt.text(p.nasiya3mMonthly) + " " + unit + "/oy").append('\n');
        sb.append("⚙️ ").append(Msg.esc(RuleText.of(p))).append(" · reference ")
                .append(p.referencePrice == null ? "—" : Fmt.text(p.referencePrice)).append('\n');
        sb.append("📉 30 d: ").append(min == null ? "—" : Fmt.text(min)).append(" … ").append(max == null ? "—" : Fmt.text(max)).append('\n');
        sb.append("🕑 Checked ").append(p.lastCheckedAt == null ? "—" : time(p.lastCheckedAt, DMHM));
        if (p.enabled) sb.append(" · next ").append(time(Math.max(p.nextCheckAt, now), HM));
        if (!p.enabled) sb.append("\n⏸ Paused").append(p.pausedReason == null ? "" : " (" + Msg.esc(p.pausedReason) + ")");
        if (p.failCount > 0) sb.append("\n⚠️ ").append(p.failCount).append(" failed check(s) in a row");
        if (p.groupId != null) sb.append("\n🔗 Group #").append(p.groupId).append(" · /compare ").append(p.groupId);
        Kb kb = Kb.create().row()
                .cb(p.enabled ? "⏸ Pause" : "▶️ Resume", "pa:" + p.id)
                .cb("⚙️ Edit rule", "er:" + p.id)
                .row().cb("📈 History", "ph:" + p.id).cb("🖼 Card", "pc:" + p.id)
                .row().cb("🗑 Delete", "pd:" + p.id).url("🔗 Open", p.normalizedUrl)
                .row().cb("◀ All products", "pl:0");
        if (editMessageId != null) tg.editMessageText(user, editMessageId, sb.toString(), kb.build(), p.imageUrl);
        else tg.sendMessage(user, sb.toString(), kb.build(), p.imageUrl);
    }

    // ------------------------------------------------------------------ image card (notify thread)
    public void imageCard(long user, long id) throws TelegramException {
        Optional<Product> op = products.find(id, user);
        if (op.isEmpty()) { tg.sendMessage(user, msg.t("not_found")); return; }
        Product p = op.get();
        tg.sendChatAction(user, "upload_photo");
        long now = System.currentTimeMillis();
        List<Observation> obs = observations.okSince(p.id, now - 30 * DAY);
        List<BigDecimal> series = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        int step = Math.max(1, obs.size() / 60);
        for (int i = 0; i < obs.size(); i += step) {
            series.add(obs.get(i).amount());
            labels.add(time(obs.get(i).observedAt(), DM));
        }
        if (!obs.isEmpty() && (obs.size() - 1) % step != 0) {
            Observation last = obs.get(obs.size() - 1);
            series.add(last.amount());
            labels.add(time(last.observedAt(), DM));
        }
        if (!labels.isEmpty() && labels.get(labels.size() - 1).equals(time(now, DM))) labels.set(labels.size() - 1, "Today");
        BigDecimal min = observations.minOkSince(p.id, now - 30 * DAY);
        BigDecimal max = observations.maxOkSince(p.id, now - 30 * DAY);
        boolean lowest = min != null && p.lastPrice != null && p.lastPrice.compareTo(min) <= 0 && max != null && max.compareTo(min) > 0;
        CardItem item = new CardItem(p.id, p.title, p.variantLabel, p.shopName(), p.normalizedUrl, thumbs.get(p.imageUrl),
                null, p.lastPrice, p.currency, p.nasiya3mMonthly, lowest, null, false, false,
                p.availability == Availability.OUT_OF_STOCK);
        String checked = p.lastCheckedAt == null ? "—" : time(p.lastCheckedAt, HM);
        byte[] png = renderer.product(new CardRenderer.ProductCard(item, series, labels, min, max, p.referencePrice,
                RuleText.of(p), p.availability.name(), checked,
                new CardRenderer.Footer("Price Monitor  ·  #" + p.id + "  ·  checked " + checked,
                        p.enabled ? "next check " + time(Math.max(p.nextCheckAt, now), HM) : "paused")));
        String caption = "<b>#" + p.id + "</b> <a href=\"" + Msg.esc(p.normalizedUrl) + "\">" + Msg.esc(shorten(p.title, 80))
                + "</a>\n" + (p.lastPrice == null ? "—" : Fmt.text(p.lastPrice) + " " + Fmt.unit(p.currency)) + " · " + Msg.esc(p.shopName());
        tg.sendPhoto(user, png, "product-" + p.id + ".png", caption, Kb.create().row()
                .cb(p.enabled ? "⏸ Pause" : "▶️ Resume", "pa:" + p.id).cb("⚙️ Edit rule", "er:" + p.id)
                .row().cb("📈 History", "ph:" + p.id).cb("🗑 Delete", "pd:" + p.id).url("🔗 Open", p.normalizedUrl).build());
    }

    // ------------------------------------------------------------------ history
    public void history(long user, long id) throws TelegramException {
        Optional<Product> op = products.find(id, user);
        if (op.isEmpty()) { tg.sendMessage(user, msg.t("not_found")); return; }
        Product p = op.get();
        List<Observation> obs = new ArrayList<>(observations.latest(p.id, 30));
        java.util.Collections.reverse(obs);
        List<BigDecimal> ok = obs.stream().filter(o -> o.status() == ObsStatus.OK && o.amount() != null).map(Observation::amount).toList();
        StringBuilder sb = new StringBuilder("<b>📈 #" + p.id + " " + Msg.esc(shorten(p.title, 50)) + "</b>\n");
        sb.append(sparkline(ok)).append("\n<pre>");
        for (Observation o : obs) {
            sb.append(time(o.observedAt(), DMHM)).append("  ")
                    .append(o.amount() == null ? "        —" : String.format("%12s", Fmt.text(o.amount())))
                    .append("  ").append(o.status() == ObsStatus.OK ? "" : o.status().name().toLowerCase())
                    .append(o.errorCode() != null && o.status() != ObsStatus.OK ? " " + o.errorCode().toLowerCase() : "")
                    .append('\n');
        }
        sb.append("</pre>");
        tg.sendMessage(user, sb.toString(), Kb.create().cb("◀ Product", "pp:" + p.id).build(), null);
    }

    public static String sparkline(List<BigDecimal> values) {
        if (values.size() < 2) return "";
        BigDecimal min = values.stream().min(BigDecimal::compareTo).get();
        BigDecimal max = values.stream().max(BigDecimal::compareTo).get();
        double range = max.subtract(min).doubleValue();
        StringBuilder sb = new StringBuilder();
        for (BigDecimal v : values) {
            int idx = range == 0 ? 3 : (int) Math.round((v.subtract(min).doubleValue() / range) * (BARS.length() - 1));
            sb.append(BARS.charAt(idx));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ comparison
    public void compare(long user, long groupId) throws TelegramException {
        List<Product> g = products.byGroup(groupId).stream().filter(p -> p.ownerUserId == user).toList();
        if (g.size() < 2) { tg.sendMessage(user, msg.t("compare_need")); return; }
        tg.sendChatAction(user, "upload_photo");
        Product cheapest = GroupService.cheapest(g).orElse(null);
        Product cheapestNasiya = g.stream().filter(p -> p.nasiya3mMonthly != null && p.availability != Availability.OUT_OF_STOCK)
                .min((a, b) -> a.nasiya3mMonthly.compareTo(b.nasiya3mMonthly)).orElse(null);
        List<Product> sorted = new ArrayList<>(g);
        sorted.sort((a, b) -> {
            boolean ua = a.availability == Availability.OUT_OF_STOCK || a.lastPrice == null;
            boolean ub = b.availability == Availability.OUT_OF_STOCK || b.lastPrice == null;
            if (ua != ub) return ua ? 1 : -1;
            if (a.lastPrice == null || b.lastPrice == null) return 0;
            return a.lastPrice.compareTo(b.lastPrice);
        });
        List<CardRenderer.CompareRow> rows = new ArrayList<>();
        StringBuilder cap = new StringBuilder("<b>⚖️ Group #" + groupId + "</b>");
        int i = 0;
        for (Product p : sorted) {
            CardItem it = detailedItem(p, System.currentTimeMillis());
            rows.add(new CardRenderer.CompareRow(it, cheapest != null && cheapest.id == p.id,
                    cheapestNasiya != null && cheapestNasiya.id == p.id, p.lastCheckedAt == null ? null : time(p.lastCheckedAt, HM)));
            cap.append("\n").append(++i).append(". <a href=\"").append(Msg.esc(p.normalizedUrl)).append("\">")
                    .append(Msg.esc(p.shopName())).append("</a> — ")
                    .append(p.lastPrice == null ? "—" : Fmt.text(p.lastPrice) + " " + Fmt.unit(p.currency))
                    .append(p.availability == Availability.OUT_OF_STOCK ? " (unavailable)" : "")
                    .append(cheapest != null && cheapest.id == p.id ? " 🏆" : "");
        }
        String title = misc.groupName(groupId, user).orElse(g.get(0).title);
        String sub = g.size() + " shops  ·  cheapest: " + (cheapest == null ? "—" : cheapest.shopName()) + "  ·  change since added  ·  "
                + time(System.currentTimeMillis(), DMHM);
        byte[] png = renderer.comparison(title, sub, rows,
                new CardRenderer.Footer("Price Monitor  ·  group #" + groupId, "Unavailable listings never count as cheapest"));
        tg.sendPhoto(user, png, "compare-" + groupId + ".png", cap.length() > 1000 ? cap.substring(0, 1000) : cap.toString(), null);
    }

    // ------------------------------------------------------------------ status
    public void status(long user) throws TelegramException {
        Runtime rt = Runtime.getRuntime();
        long heapUsed = (rt.totalMemory() - rt.freeMemory()) >> 20;
        long heapCommitted = rt.totalMemory() >> 20;
        long nonHeap = ManagementFactory.getMemoryMXBean().getNonHeapMemoryUsage().getCommitted() >> 20;
        long privateMb = -1;
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
            privateMb = os.getCommittedVirtualMemorySize() >> 20;
        }
        int[] st = products.stats(user);
        long now = System.currentTimeMillis();
        Long next = products.nextDueAt();
        Duration up = Duration.ofMillis(now - startedAt);
        StringBuilder sb = new StringBuilder("<b>📊 Status</b>\n");
        sb.append("Uptime: ").append(up.toDays()).append("d ").append(up.toHoursPart()).append("h ").append(up.toMinutesPart()).append("m\n");
        sb.append("Memory: heap ").append(heapUsed).append("/").append(heapCommitted).append(" MB · non-heap ")
                .append(nonHeap).append(" MB").append(privateMb > 0 ? " · process (private) " + privateMb + " MB" : "").append('\n');
        sb.append("Products: ").append(st[0]).append(" tracked · ").append(st[1]).append(" paused · ").append(st[2]).append(" failing\n");
        sb.append("Last check: ").append(scheduler.lastCheckAt() == 0 ? "—" : time(scheduler.lastCheckAt(), HM))
                .append(" · next: ").append(next == null ? "—" : time(Math.max(next, now), HM)).append('\n');
        sb.append("Pending alerts: ").append(alerts.countPending(user)).append('\n');
        long mute = misc.setting("mute:" + user).map(Long::parseLong).orElse(0L);
        if (mute > now) sb.append("🔕 Muted until ").append(time(mute, DMHM)).append('\n');
        sb.append("Quiet hours: ").append(misc.setting("quiet:" + user).orElse(props.getQuietHours())).append('\n');
        List<Observation> errs = observations.lastErrors(user, 3);
        if (!errs.isEmpty()) {
            sb.append("\nLast errors:");
            for (Observation o : errs) {
                sb.append("\n · #").append(o.productId()).append(" ").append(time(o.observedAt(), DMHM)).append(" ")
                        .append(o.status().name().toLowerCase()).append(o.errorCode() == null ? "" : " " + o.errorCode().toLowerCase());
            }
        }
        tg.sendMessage(user, sb.toString());
    }

    // ------------------------------------------------------------------ export
    public void export(long user) throws TelegramException {
        StringBuilder p = new StringBuilder("id,title,shop,url,currency,last_price,reference_price,nasiya_3m_monthly,availability,rule,rule_value,enabled,group_id\n");
        for (Product x : products.allByOwner(user)) {
            p.append(x.id).append(',').append(csv(x.title)).append(',').append(csv(x.shopName())).append(',').append(csv(x.normalizedUrl))
                    .append(',').append(x.currency).append(',').append(plain(x.lastPrice)).append(',').append(plain(x.referencePrice))
                    .append(',').append(plain(x.nasiya3mMonthly)).append(',').append(x.availability).append(',').append(x.ruleMode)
                    .append(',').append(plain(x.ruleValue)).append(',').append(x.enabled).append(',')
                    .append(x.groupId == null ? "" : x.groupId).append('\n');
        }
        StringBuilder h = new StringBuilder("product_id,observed_at,status,amount,currency,nasiya_3m_monthly,availability,method,error\n");
        DateTimeFormatter iso = DateTimeFormatter.ISO_OFFSET_DATE_TIME;
        for (Observation o : observations.allForOwner(user, System.currentTimeMillis() - 730 * DAY)) {
            h.append(o.productId()).append(',').append(time(o.observedAt(), iso)).append(',').append(o.status()).append(',')
                    .append(plain(o.amount())).append(',').append(o.currency() == null ? "" : o.currency()).append(',')
                    .append(plain(o.nasiya3mMonthly())).append(',').append(o.availability() == null ? "" : o.availability())
                    .append(',').append(o.extractionMethod() == null ? "" : csv(o.extractionMethod())).append(',')
                    .append(o.errorCode() == null ? "" : o.errorCode()).append('\n');
        }
        byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        tg.sendDocument(user, concat(bom, p.toString().getBytes(StandardCharsets.UTF_8)), "products.csv", "text/csv", null, null);
        tg.sendDocument(user, concat(bom, h.toString().getBytes(StandardCharsets.UTF_8)), "history.csv", "text/csv", null, null);
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] r = new byte[a.length + b.length];
        System.arraycopy(a, 0, r, 0, a.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    private static String plain(BigDecimal v) { return v == null ? "" : v.toPlainString(); }

    private static String csv(String s) {
        if (s == null) return "";
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    static String shorten(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max - 1).stripTrailing() + "…";
    }
}
