package uz.pricemonitor.notify;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import uz.pricemonitor.config.AppProperties;
import uz.pricemonitor.model.Enums.AlertType;
import uz.pricemonitor.model.Enums.Availability;
import uz.pricemonitor.model.Product;
import uz.pricemonitor.render.CardItem;
import uz.pricemonitor.render.CardRenderer;
import uz.pricemonitor.render.Fmt;
import uz.pricemonitor.render.ThumbnailService;
import uz.pricemonitor.store.AlertRepo;
import uz.pricemonitor.store.AlertRepo.Alert;
import uz.pricemonitor.store.MiscRepo;
import uz.pricemonitor.store.ProductRepo;
import uz.pricemonitor.telegram.Kb;
import uz.pricemonitor.telegram.Msg;
import uz.pricemonitor.telegram.TelegramApi;
import uz.pricemonitor.telegram.TelegramApi.TelegramException;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Pending-alert outbox → one digest message (2K card + HTML caption) per user. Coalescing window, quiet hours, mute,
 * pagination (7 per card), "Full quality" via sendDocument, text fallback when rendering fails.
 * Alerts are marked SENT only after Telegram returns ok. Runs on the notify thread only.
 */
@Service
public class DigestService {
    private static final Logger log = LoggerFactory.getLogger(DigestService.class);
    public static final int PAGE = uz.pricemonitor.render.CardRenderer.MAX_ROWS;
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DAY_MON = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH);

    private final AlertRepo alerts;
    private final ProductRepo products;
    private final MiscRepo misc;
    private final TelegramApi tg;
    private final ThumbnailService thumbs;
    private final AppProperties props;
    private final CardRenderer renderer = new CardRenderer();
    private final ObjectMapper json = new ObjectMapper();

    public DigestService(AlertRepo alerts, ProductRepo products, MiscRepo misc, TelegramApi tg, ThumbnailService thumbs,
                         AppProperties props) {
        this.alerts = alerts;
        this.products = products;
        this.misc = misc;
        this.tg = tg;
        this.thumbs = thumbs;
        this.props = props;
    }

    // ------------------------------------------------------------------ policy
    public boolean isQuiet(long owner, long now) {
        LocalTime[] w = props.quietWindow(misc.setting("quiet:" + owner).orElse(null));
        if (w == null) return false;
        LocalTime t = ZonedDateTime.ofInstant(Instant.ofEpochMilli(now), props.zone()).toLocalTime();
        return inWindow(t, w[0], w[1]);
    }

    static boolean inWindow(LocalTime t, LocalTime start, LocalTime end) {
        if (start.equals(end)) return false;
        return start.isBefore(end) ? !t.isBefore(start) && t.isBefore(end) : !t.isBefore(start) || t.isBefore(end);
    }

    public long mutedUntil(long owner) {
        return misc.setting("mute:" + owner).map(Long::parseLong).orElse(0L);
    }

    // ------------------------------------------------------------------ flushing
    /** Called every minute on the notify thread. */
    public void flushAll() {
        for (Long owner : alerts.ownersWithPending()) {
            try {
                flush(owner, false);
            } catch (Exception e) {
                log.error("digest flush failed for owner {}", owner, e);
            }
        }
    }

    /** @return true when a digest was sent */
    public boolean flush(long owner, boolean force) {
        List<Alert> all = alerts.pending(owner);
        if (all.isEmpty()) return false;
        long now = System.currentTimeMillis();
        // 0% nasiya deals are told on their own, right away (no coalescing window), each as a separate message
        List<Alert> deals = all.stream().filter(a -> a.type() == AlertType.NASIYA_DEAL).toList();
        boolean sentDeal = false;
        if (!deals.isEmpty() && (force || (!isQuiet(owner, now) && mutedUntil(owner) <= now))) {
            Map<Long, Alert> latest = new LinkedHashMap<>(); // several changes before sending: tell the newest only
            List<Long> superseded = new ArrayList<>();
            for (Alert d : deals) {
                Alert old = latest.put(d.productId(), d);
                if (old != null) superseded.add(old.id());
            }
            if (!superseded.isEmpty()) alerts.markSent(superseded, now);
            for (Alert d : latest.values()) sentDeal |= sendDeal(owner, d);
        }
        List<Alert> pending = all.stream().filter(a -> a.type() != AlertType.NASIYA_DEAL).toList();
        if (pending.isEmpty()) return sentDeal;
        if (!force) {
            long oldest = pending.get(0).createdAt();
            if (now - oldest < props.getDigestCoalesceMinutes() * 60_000L) return false;
            if (isQuiet(owner, now)) return false;
            if (mutedUntil(owner) > now) return false;
        }
        List<DigestEntry> entries = entries(pending);
        if (entries.isEmpty()) {
            alerts.markSent(pending.stream().map(Alert::id).toList(), now); // products deleted meanwhile
            return false;
        }
        List<Long> ids = pending.stream().map(Alert::id).toList();
        String idsJson;
        try {
            idsJson = json.writeValueAsString(ids);
        } catch (IOException e) {
            idsJson = ids.toString();
        }
        long digestId = misc.insertDigest(owner, null, now, idsJson, null);
        String caption = CaptionBuilder.build(entries);
        ArrayNode kb = keyboard(digestId, entries.size(), 0, true);

        byte[] png = null;
        Path file = null;
        try {
            png = renderPage(owner, entries, 0);
            file = props.cardsDir().resolve("digest-" + digestId + ".png");
            Files.write(file, png);
        } catch (Exception e) {
            log.error("digest render failed, falling back to text", e);
        }
        try {
            long msgId;
            if (png != null) {
                try {
                    msgId = tg.sendPhoto(owner, png, "price-drops.png", caption, kb);
                } catch (TelegramException e) {
                    if (e.network || e.retryAfter != null) throw e;
                    log.warn("sendPhoto rejected ({}), sending text digest", e.getMessage());
                    msgId = tg.sendMessage(owner, caption, keyboard(digestId, entries.size(), 0, false), null);
                }
            } else {
                msgId = tg.sendMessage(owner, caption, keyboard(digestId, entries.size(), 0, false), null);
            }
            alerts.markSent(ids, System.currentTimeMillis());
            misc.setDigestMessage(digestId, msgId, file == null ? null : file.toString());
            log.info("digest sent owner={} items={} alerts={}", owner, entries.size(), ids.size());
            return true;
        } catch (TelegramException e) {
            log.warn("digest send failed ({}); alerts stay pending{}", e.getMessage(),
                    e.retryAfter != null ? ", retry_after=" + e.retryAfter : "");
            misc.deleteDigest(digestId);
            if (file != null) try { Files.deleteIfExists(file); } catch (IOException ignored) { /* ignore */ }
            return false;
        }
    }

    /**
     * One 0% nasiya deal as its own message: a one-row card plus a caption with the maths.
     * Alert fields: newAmount = cash price, oldAmount = 3-month total, low30d = monthly payment.
     */
    boolean sendDeal(long owner, Alert a) {
        Optional<Product> op = products.find(a.productId());
        if (op.isEmpty()) {
            alerts.markSent(List.of(a.id()), System.currentTimeMillis());
            return false;
        }
        Product p = op.get();
        String unit = Fmt.unit(p.currency);
        BigDecimal cash = a.newAmount();
        BigDecimal total = a.oldAmount();
        BigDecimal monthly = a.low30d() != null ? a.low30d() : p.nasiya3mMonthly;
        BigDecimal markup = uz.pricemonitor.tracking.NasiyaDeal.markupPercent(cash, total);
        boolean zero = markup == null || uz.pricemonitor.tracking.NasiyaDeal.isZero(markup);
        String pct = markup == null ? "" : markup.stripTrailingZeros().toPlainString() + "%";
        boolean changed = a.fakeDiscountSince() != null;
        String head = zero ? "💳 <b>0% nasiya deal</b> · 3 months for the cash price"
                : "💳 <b>Good nasiya deal</b> · 3 months for only +" + pct;
        StringBuilder cap = new StringBuilder(head).append(changed ? "  🔁 <i>changed since last check</i>" : "").append('\n')
                .append("<b>#").append(p.id).append("</b> <a href=\"").append(Msg.esc(p.normalizedUrl)).append("\">")
                .append(Msg.esc(CaptionBuilder.shorten(p.title, 70))).append("</a>\n")
                .append("Cash: <b>").append(Fmt.text(cash)).append(' ').append(unit).append("</b>\n");
        if (monthly != null) {
            cap.append("Nasiya 3 oy: <b>").append(Fmt.text(monthly)).append(' ').append(unit).append("</b> × 3");
            if (total != null) cap.append(" = ").append(Fmt.text(total)).append(' ').append(unit);
            cap.append('\n');
        }
        if (total != null && cash != null) {
            BigDecimal extra = total.subtract(cash);
            cap.append(extra.signum() <= 0 ? "✅ No overpayment: you pay nothing extra for splitting it"
                    : zero ? "✅ Only " + Fmt.text(extra) + " " + unit + " more than cash (rounding)"
                    : "✅ Only " + Fmt.text(extra) + " " + unit + " (+" + pct + ") more than cash; shops usually charge ~12%")
                    .append('\n');
        }
        cap.append("🛒 ").append(Msg.esc(p.shopName()));
        ArrayNode kb = Kb.create().cb("📦 Open #" + p.id, "pp:" + p.id).url("🔗 Open in shop", p.normalizedUrl).build();
        CardItem item = new CardItem(p.id, p.title, p.variantLabel, p.shopName(), p.normalizedUrl, thumbs.get(p.imageUrl),
                null, cash, p.currency, monthly, false, null, false, false, false);
        try {
            long msgId;
            try {
                ZonedDateTime z = ZonedDateTime.ofInstant(Instant.ofEpochMilli(System.currentTimeMillis()), props.zone());
                String title = zero ? "0% nasiya: 3 months = cash price" : "Good nasiya: 3 months for +" + pct;
                String sub = (zero ? "Pay in 3 parts with no overpayment" : "Pay in 3 parts for only " + pct + " more")
                        + (changed ? "  ·  changed" : "") + "  ·  Today, " + z.format(HM);
                byte[] png = renderer.nasiyaDeal(item, zero ? "0% nasiya · 3 oy" : "+" + pct + " nasiya · 3 oy",
                        new CardRenderer.Header(title, sub, null, p.currency), footer(owner));
                msgId = tg.sendPhoto(owner, png, "nasiya-deal-" + p.id + ".png", cap.toString(), kb);
            } catch (TelegramException e) {
                if (e.network || e.retryAfter != null) throw e;
                msgId = tg.sendMessage(owner, cap.toString(), kb, null);
            } catch (RuntimeException e) {
                log.error("nasiya deal render failed, sending text", e);
                msgId = tg.sendMessage(owner, cap.toString(), kb, null);
            }
            alerts.markSent(List.of(a.id()), System.currentTimeMillis());
            log.info("nasiya deal sent owner={} product={} msg={}", owner, p.id, msgId);
            return true;
        } catch (TelegramException e) {
            log.warn("nasiya deal send failed ({}); stays pending", e.getMessage());
            return false;
        }
    }

    private ArrayNode keyboard(long digestId, int total, int page, boolean withPhoto) {
        Kb kb = Kb.create().row();
        if (withPhoto) kb.cb("📄 Full quality", "fq:" + digestId);
        kb.cb("📋 Details", "dd:" + digestId);
        kb.row().cb("🔕 Mute 24h", "mu:24").cb("📦 All products", "pl:0");
        int shown = (page + 1) * PAGE;
        if (total > shown) kb.row().cb("+" + (total - shown) + " more", "dm:" + digestId + ":" + (page + 1));
        return kb.build();
    }

    byte[] renderPage(long owner, List<DigestEntry> entries, int page) {
        long now = System.currentTimeMillis();
        int from = page * PAGE;
        List<DigestEntry> slice = entries.subList(Math.min(from, entries.size()), Math.min(from + PAGE, entries.size()));
        int more = Math.max(0, entries.size() - from - slice.size());
        List<CardItem> items = new ArrayList<>();
        for (DigestEntry e : slice) items.add(toCardItem(e));

        long cheaper = entries.stream().filter(DigestEntry::drop).count();
        long back = entries.stream().filter(e -> e.backInStock() && !e.drop()).count();
        String title;
        if (cheaper > 0) title = cheaper + (cheaper == 1 ? " product got cheaper" : " products got cheaper");
        else if (back > 0) title = back + (back == 1 ? " product is back in stock" : " products are back in stock");
        else title = entries.size() + (entries.size() == 1 ? " price update" : " price updates");
        ZonedDateTime z = ZonedDateTime.ofInstant(Instant.ofEpochMilli(now), props.zone());
        List<String> sub = new ArrayList<>();
        if (cheaper > 0 && back > 0) sub.add("+ " + back + " back in stock");
        if (page > 0) sub.add("page " + (page + 1));
        sub.add((z.toLocalDate().equals(LocalDate.now(props.zone())) ? "Today, " : "") + z.format(HM));
        sub.add(props.getTimezone());
        BigDecimal savings = entries.stream().filter(DigestEntry::drop).filter(e -> "UZS".equals(e.product().currency))
                .map(DigestEntry::dropAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        return renderer.digest(items, more,
                new CardRenderer.Header(title, String.join("  ·  ", sub), savings, "UZS"),
                footer(owner));
    }

    CardRenderer.Footer footer(long owner) {
        int tracking = products.countEnabled(owner);
        Long next = products.nextDueAt();
        String nextTxt = next == null ? "—" : ZonedDateTime.ofInstant(Instant.ofEpochMilli(Math.max(next,
                System.currentTimeMillis())), props.zone()).format(HM);
        return new CardRenderer.Footer("Price Monitor  ·  tracking " + tracking + " products  ·  next check " + nextTxt,
                "Tap a product in the caption to open it");
    }

    CardItem toCardItem(DigestEntry e) {
        Product p = e.product();
        String fake = e.fakeSince() == null ? null
                : ZonedDateTime.ofInstant(Instant.ofEpochMilli(e.fakeSince()), props.zone()).format(DAY_MON);
        return new CardItem(p.id, p.title, p.variantLabel, p.shopName(), p.normalizedUrl, thumbs.get(p.imageUrl),
                e.drop() ? e.oldPrice() : null, e.newPrice() != null ? e.newPrice() : p.lastPrice, p.currency,
                p.nasiya3mMonthly, e.lowest30(), e.drop() ? fake : null, e.backInStock(), e.newCheapest(),
                p.availability == Availability.OUT_OF_STOCK);
    }

    /** Merges alerts per product and orders: biggest % drop first, then back in stock, then the rest. */
    List<DigestEntry> entries(List<Alert> list) {
        Map<Long, List<Alert>> byProduct = new LinkedHashMap<>();
        for (Alert a : list) {
            if (a.type() == AlertType.NASIYA_DEAL) continue; // sent on its own by sendDeal
            byProduct.computeIfAbsent(a.productId(), k -> new ArrayList<>()).add(a);
        }
        List<DigestEntry> out = new ArrayList<>();
        for (Map.Entry<Long, List<Alert>> en : byProduct.entrySet()) {
            Optional<Product> p = products.find(en.getKey());
            if (p.isEmpty()) continue;
            List<Alert> as = en.getValue();
            List<Alert> drops = as.stream().filter(a -> a.type() == AlertType.PRICE_DROP).toList();
            boolean back = as.stream().anyMatch(a -> a.type() == AlertType.BACK_IN_STOCK);
            boolean cheapest = as.stream().anyMatch(a -> a.type() == AlertType.NEW_CHEAPEST_SHOP);
            List<Alert> nasiya = as.stream().filter(a -> a.type() == AlertType.NASIYA_DROP).toList();
            BigDecimal oldP = null, newP = null, low = null;
            Long fake = null;
            if (!drops.isEmpty()) {
                oldP = drops.get(0).oldAmount();
                Alert last = drops.get(drops.size() - 1);
                newP = last.newAmount();
                low = last.low30d();
                fake = drops.stream().map(Alert::fakeDiscountSince).filter(x -> x != null).reduce((a, b) -> b).orElse(null);
            } else if (cheapest) {
                Alert c = as.stream().filter(a -> a.type() == AlertType.NEW_CHEAPEST_SHOP).reduce((a, b) -> b).get();
                oldP = c.oldAmount();
                newP = c.newAmount();
            } else if (back) {
                newP = as.stream().filter(a -> a.type() == AlertType.BACK_IN_STOCK).reduce((a, b) -> b).get().newAmount();
            } else if (!nasiya.isEmpty()) {
                oldP = nasiya.get(0).oldAmount();
                newP = nasiya.get(nasiya.size() - 1).newAmount();
            }
            boolean isDrop = oldP != null && newP != null && newP.compareTo(oldP) < 0 && !drops.isEmpty();
            if (!drops.isEmpty() && !isDrop && !back && !cheapest) continue; // drops cancelled each other out
            out.add(new DigestEntry(p.get(), as.stream().map(Alert::id).toList(), oldP, newP, low, fake, isDrop, back,
                    cheapest, !nasiya.isEmpty() && drops.isEmpty() && !back && !cheapest));
        }
        out.sort(Comparator.comparing((DigestEntry e) -> !e.drop())
                .thenComparing(Comparator.comparing(DigestEntry::dropPercent).reversed())
                .thenComparing(e -> !e.backInStock()));
        return out;
    }

    // ------------------------------------------------------------------ buttons
    private List<DigestEntry> entriesOf(long digestId, long owner) {
        MiscRepo.Digest d = misc.digest(digestId).filter(x -> x.ownerUserId() == owner).orElse(null);
        if (d == null) return List.of();
        try {
            List<Long> ids = List.of(json.readValue(d.alertIds(), Long[].class));
            return entries(alerts.byIds(ids));
        } catch (IOException e) {
            return List.of();
        }
    }

    public void sendFullQuality(long owner, long digestId) throws TelegramException {
        MiscRepo.Digest d = misc.digest(digestId).filter(x -> x.ownerUserId() == owner).orElse(null);
        byte[] png = null;
        if (d != null && d.cardPath() != null) {
            try { png = Files.readAllBytes(Path.of(d.cardPath())); } catch (IOException ignored) { /* re-render */ }
        }
        if (png == null) {
            List<DigestEntry> es = entriesOf(digestId, owner);
            if (es.isEmpty()) { tg.sendMessage(owner, "This card has expired."); return; }
            png = renderPage(owner, es, 0);
        }
        tg.sendDocument(owner, png, "price-drops-" + digestId + ".png", "image/png", null, null);
    }

    public void sendPage(long owner, long digestId, int page) throws TelegramException {
        List<DigestEntry> es = entriesOf(digestId, owner);
        if (es.size() <= page * PAGE) { tg.sendMessage(owner, "No more items."); return; }
        byte[] png = renderPage(owner, es, page);
        List<DigestEntry> slice = es.subList(page * PAGE, Math.min(es.size(), (page + 1) * PAGE));
        tg.sendPhoto(owner, png, "price-drops-" + (page + 1) + ".png", CaptionBuilder.build(slice),
                keyboard(digestId, es.size(), page, false));
    }

    public void sendDetails(long owner, long digestId) throws TelegramException {
        List<DigestEntry> es = entriesOf(digestId, owner);
        if (es.isEmpty()) { tg.sendMessage(owner, "These alerts are no longer available."); return; }
        StringBuilder sb = new StringBuilder("<b>📋 Details</b>\n");
        for (DigestEntry e : es) {
            Product p = e.product();
            String unit = Fmt.unit(p.currency);
            sb.append("\n<b>#").append(p.id).append("</b> <a href=\"").append(Msg.esc(p.normalizedUrl)).append("\">")
                    .append(Msg.esc(CaptionBuilder.shorten(p.title, 60))).append("</a> · ").append(Msg.esc(p.shopName())).append('\n');
            if (e.drop()) {
                sb.append("   ").append(Fmt.text(e.oldPrice())).append(" → <b>").append(Fmt.text(e.newPrice())).append("</b> ")
                        .append(unit).append(" (").append(Fmt.MINUS).append(Fmt.text(e.dropAmount())).append(", ")
                        .append(Fmt.dropPct(e.dropPercent())).append(")\n");
            } else if (e.newPrice() != null) {
                sb.append("   <b>").append(Fmt.text(e.newPrice())).append("</b> ").append(unit).append('\n');
            }
            if (e.low30d() != null) sb.append("   Lowest 30 d: ").append(Fmt.text(e.low30d())).append('\n');
            sb.append("   Nasiya 3 oy: ").append(p.nasiya3mMonthly == null ? "—" : Fmt.text(p.nasiya3mMonthly) + " " + unit + "/oy").append('\n');
            sb.append("   Rule: ").append(Msg.esc(RuleText.of(p))).append(" · reference ")
                    .append(p.referencePrice == null ? "—" : Fmt.text(p.referencePrice)).append('\n');
            if (e.fakeSince() != null) {
                sb.append("   ⚠️ Price was raised on ").append(ZonedDateTime.ofInstant(Instant.ofEpochMilli(e.fakeSince()),
                        props.zone()).format(DAY_MON)).append(" before this drop\n");
            }
            if (e.backInStock()) sb.append("   ✅ Back in stock\n");
            if (e.newCheapest()) sb.append("   🏆 Now the cheapest shop in its group\n");
            if (sb.length() > 3600) { sb.append("\n…"); break; }
        }
        tg.sendMessage(owner, sb.toString(), Kb.create().cb("📦 All products", "pl:0").build(), null);
    }

    /** Deletes rendered digest PNGs older than 7 days. */
    public void cleanupCards() {
        long cutoff = System.currentTimeMillis() - 7L * 86_400_000L;
        try (Stream<Path> s = Files.list(props.cardsDir())) {
            s.filter(f -> {
                try { return Files.getLastModifiedTime(f).toMillis() < cutoff; } catch (IOException e) { return false; }
            }).forEach(f -> { try { Files.deleteIfExists(f); } catch (IOException ignored) { /* ignore */ } });
        } catch (IOException ignored) {
            // folder missing
        }
    }
}
