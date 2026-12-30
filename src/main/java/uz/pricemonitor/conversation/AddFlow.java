package uz.pricemonitor.conversation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import uz.pricemonitor.compare.GroupService;
import uz.pricemonitor.config.AppProperties;
import uz.pricemonitor.extract.Candidate;
import uz.pricemonitor.extract.Extraction;
import uz.pricemonitor.extract.ExtractorService;
import uz.pricemonitor.extract.MoneyParser;
import uz.pricemonitor.fetch.DomainLimiter;
import uz.pricemonitor.fetch.FetchResult;
import uz.pricemonitor.fetch.SafeFetcher;
import uz.pricemonitor.fetch.UrlTools;
import uz.pricemonitor.model.Enums.Availability;
import uz.pricemonitor.model.Enums.CandidateKind;
import uz.pricemonitor.model.Enums.ObsStatus;
import uz.pricemonitor.model.Enums.RuleMode;
import uz.pricemonitor.model.Product;
import uz.pricemonitor.model.Shops;
import uz.pricemonitor.notify.RuleText;
import uz.pricemonitor.render.CardItem;
import uz.pricemonitor.render.CardRenderer;
import uz.pricemonitor.render.Fmt;
import uz.pricemonitor.render.ThumbnailService;
import uz.pricemonitor.store.MiscRepo;
import uz.pricemonitor.store.ObservationRepo;
import uz.pricemonitor.store.ProductRepo;
import uz.pricemonitor.support.Workers;
import uz.pricemonitor.telegram.Kb;
import uz.pricemonitor.telegram.Msg;
import uz.pricemonitor.telegram.TelegramApi;
import uz.pricemonitor.telegram.TelegramApi.TelegramException;
import uz.pricemonitor.tracking.IntervalPolicy;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Add flow state machine, persisted in conversation_state (survives restarts, expires after 24 h).
 * Callback data: "a:&lt;v&gt;:&lt;action&gt;[:arg]" where v is a per-flow random token, so stale buttons are rejected.
 */
@Service
public class AddFlow {
    private static final Logger log = LoggerFactory.getLogger(AddFlow.class);
    private static final long TTL = 24 * 3_600_000L;
    private static final double CONFIDENT = 0.7;

    private final ObjectMapper json = new ObjectMapper();
    private final MiscRepo misc;
    private final ProductRepo products;
    private final ObservationRepo observations;
    private final SafeFetcher fetcher;
    private final DomainLimiter limiter;
    private final ExtractorService extractor;
    private final TelegramApi tg;
    private final Msg msg;
    private final Workers workers;
    private final IntervalPolicy interval;
    private final GroupService groups;
    private final AppProperties props;
    private final ThumbnailService thumbs;
    private final CardRenderer renderer = new CardRenderer();

    public AddFlow(MiscRepo misc, ProductRepo products, ObservationRepo observations, SafeFetcher fetcher,
                   DomainLimiter limiter, ExtractorService extractor, TelegramApi tg, Msg msg, Workers workers,
                   IntervalPolicy interval, GroupService groups, AppProperties props, ThumbnailService thumbs) {
        this.misc = misc;
        this.products = products;
        this.observations = observations;
        this.fetcher = fetcher;
        this.limiter = limiter;
        this.extractor = extractor;
        this.tg = tg;
        this.msg = msg;
        this.workers = workers;
        this.interval = interval;
        this.groups = groups;
        this.props = props;
        this.thumbs = thumbs;
    }

    // =====================================================================================================
    // text input
    // =====================================================================================================
    /** @return true when the text was consumed by an active step (manual price / rule value). */
    public boolean onText(long user, String text) throws TelegramException {
        Optional<MiscRepo.Conversation> conv = misc.conversation(user, System.currentTimeMillis());
        if (conv.isPresent()) {
            String st = conv.get().state();
            ObjectNode s = parse(conv.get().payload());
            if (st.equals("AWAIT_MANUAL") || st.startsWith("AWAIT_RULE:") || st.startsWith("AWAIT_PRULE:")) {
                if (!UrlTools.extractUrls(text).isEmpty()) {
                    misc.clearConversation(user); // a new link wins over the pending question
                } else {
                    Optional<BigDecimal> v = MoneyParser.parseNumber(text).filter(d -> d.signum() > 0);
                    if (v.isEmpty()) { tg.sendMessage(user, msg.t("bad_number")); return true; }
                    if (st.equals("AWAIT_MANUAL")) {
                        addManualCandidate(s, v.get());
                        save(user, "CONFIRM", s);
                        long id = tg.sendMessage(user, cardText(s), cardKeyboard(s), s.path("image").asText(null));
                        s.put("msg", id);
                        save(user, "CONFIRM", s);
                    } else if (st.startsWith("AWAIT_RULE:")) {
                        s.put("rule", st.substring("AWAIT_RULE:".length())).put("rv", v.get().toPlainString());
                        save(user, "CONFIRM", s);
                        long id = tg.sendMessage(user, cardText(s), cardKeyboard(s), s.path("image").asText(null));
                        s.put("msg", id);
                        save(user, "CONFIRM", s);
                    } else {
                        String[] p = st.split(":");
                        Product prod = products.find(Long.parseLong(p[1]), user).orElse(null);
                        misc.clearConversation(user);
                        if (prod == null) { tg.sendMessage(user, msg.t("not_found")); return true; }
                        prod.ruleMode = RuleMode.valueOf(p[2]);
                        prod.ruleValue = v.get();
                        prod.targetArmed = prod.ruleMode != RuleMode.TARGET || prod.lastPrice == null
                                || prod.lastPrice.compareTo(v.get()) > 0;
                        products.update(prod);
                        tg.sendMessage(user, "⚙️ #" + prod.id + " rule: " + Msg.esc(RuleText.of(prod)));
                    }
                    return true;
                }
            }
        }
        List<String> urls = UrlTools.extractUrls(text);
        if (urls.isEmpty()) {
            tg.sendMessage(user, msg.t("need_link"));
            return true;
        }
        if (urls.size() == 1) startSingle(user, urls.get(0));
        else startBulk(user, urls);
        return true;
    }

    // =====================================================================================================
    // single link
    // =====================================================================================================
    public void startSingle(long user, String url) throws TelegramException {
        Optional<Product> dup = products.findByUrl(user, UrlTools.normalize(url));
        if (dup.isPresent()) {
            tg.sendMessage(user, msg.t("already_tracked", dup.get().id), Kb.create().cb("📦 Open #" + dup.get().id, "pp:" + dup.get().id).build(), null);
            return;
        }
        long msgId = tg.sendMessage(user, msg.t("checking"));
        tg.sendChatAction(user, "typing");
        try {
            workers.fetch.execute(() -> {
                try {
                    runSingle(user, url, msgId);
                } catch (Exception e) {
                    log.error("add flow failed", e);
                    try { tg.editMessageText(user, msgId, msg.t("fetch_failed", "internal error"), null, null); } catch (TelegramException ignored) { /* ignore */ }
                }
            });
        } catch (RejectedExecutionException e) {
            tg.editMessageText(user, msgId, "⏳ Busy right now — please send the link again in a minute.", null, null);
        }
    }

    private record Fetched(FetchResult result, Extraction extraction) {}

    private Fetched fetchAndExtract(String url) throws InterruptedException {
        String domain = DomainLimiter.key(url);
        log.info("link received: {}", url);
        if (!limiter.acquire(domain, 90_000)) { // another request to this shop may take up to ~65 s with its retry
            log.warn("link {}: {} is busy/backing off, not fetched", url, domain);
            return new Fetched(FetchResult.fail(FetchResult.Status.RATE_LIMITED_LOCAL, url, "rate limited", 0), null);
        }
        FetchResult r;
        try {
            r = fetcher.page(url);
        } catch (RuntimeException e) {
            limiter.release(domain, false);
            log.error("link {}: fetch crashed", url, e);
            throw e;
        }
        limiter.release(domain, r.status() == FetchResult.Status.BLOCKED);
        if (!r.ok()) {
            log.warn("link FAILED {}: status={} http={} error={} final={} ms={}", url, r.status(), r.httpStatus(), r.error(),
                    r.finalUrl(), r.millis());
            return new Fetched(r, null);
        }
        Extraction ex;
        try {
            ex = extractor.extract(r);
        } catch (RuntimeException e) {
            log.error("link {}: could not read the page ({} bytes from {})", url, r.body() == null ? 0 : r.body().length,
                    r.finalUrl(), e);
            throw e;
        }
        Candidate best = ex.bestCash().orElse(null);
        if (best == null) {
            log.warn("link {}: page loaded ({} bytes, {} ms) but NO PRICE found; title=\"{}\" candidates={}", url,
                    r.body().length, r.millis(), ex.title, ex.candidates.size());
        } else {
            log.info("link {}: \"{}\" price={} {} conf={} via {} nasiya3m={} stock={} candidates={} ({} ms)", url, ex.title,
                    best.amount().toPlainString(), best.currency(), best.confidence(), best.method(), ex.nasiya3mMonthly,
                    ex.availability, ex.candidates.size(), r.millis());
        }
        return new Fetched(r, ex);
    }

    private void runSingle(long user, String url, long msgId) throws Exception {
        Fetched f = fetchAndExtract(url);
        FetchResult r = f.result();
        ObjectNode s = json.createObjectNode();
        s.put("v", ThreadLocalRandom.current().nextInt(100, 999));
        s.put("url", url);
        s.put("msg", msgId);
        s.put("rule", RuleMode.ANY_DROP.name());
        if (f.extraction() == null) {
            String nurl = UrlTools.normalize(r.finalUrl() == null ? url : r.finalUrl());
            s.put("nurl", nurl).put("domain", Shops.baseDomain(UrlTools.host(nurl))).put("title", Shops.name(UrlTools.host(nurl)));
            s.putArray("cands");
            save(user, "CONFIRM", s);
            String text = switch (r.status()) {
                case UNSAFE -> msg.t("unsafe");
                case BLOCKED -> msg.t("blocked");
                default -> msg.t("fetch_failed", r.status().name().toLowerCase().replace('_', ' '));
            };
            Kb kb = Kb.create();
            if (r.status() != FetchResult.Status.UNSAFE) kb.cb("✍️ Enter price", "a:" + s.get("v").asInt() + ":m");
            kb.cb("✖ Cancel", "a:" + s.get("v").asInt() + ":x");
            tg.editMessageText(user, msgId, text, r.status() == FetchResult.Status.UNSAFE ? null : kb.build(), null);
            if (r.status() == FetchResult.Status.UNSAFE) misc.clearConversation(user);
            return;
        }
        Extraction ex = f.extraction();
        String nurl = UrlTools.normalize(ex.finalUrl);
        Optional<Product> dup = products.findByUrl(user, nurl);
        if (dup.isPresent()) {
            tg.editMessageText(user, msgId, msg.t("already_tracked", dup.get().id),
                    Kb.create().cb("📦 Open #" + dup.get().id, "pp:" + dup.get().id).build(), null);
            return;
        }
        fill(s, ex, nurl);
        save(user, "CONFIRM", s);
        sendPreviewCard(user, msgId, s, ex);
    }

    /**
     * Replaces the "checking…" text with the designed 2K product card (photo, price, crossed-out old price, nasiya,
     * stock) and puts the details + buttons in its caption. Rendering runs on the single notify thread; if anything
     * fails the user still gets the text version.
     */
    private void sendPreviewCard(long user, long msgId, ObjectNode s, Extraction ex) {
        Runnable textOnly = () -> {
            try {
                tg.editMessageText(user, msgId, cardText(s), cardKeyboard(s), s.path("image").asText(null));
            } catch (TelegramException e) {
                log.warn("could not show product preview", e);
            }
        };
        try {
            workers.notify.execute(() -> {
                try {
                    JsonNode sel = selected(s);
                    BigDecimal price = sel == null ? null : new BigDecimal(sel.get("a").asText());
                    BigDecimal old = ex.candidates.stream().filter(c -> c.kind() == CandidateKind.OLD_PRICE)
                            .map(Candidate::amount).filter(a -> price != null && a.compareTo(price) > 0)
                            .max(BigDecimal::compareTo).orElse(null);
                    BigDecimal nasiya = s.hasNonNull("nasiya") ? new BigDecimal(s.get("nasiya").asText()) : null;
                    String avail = s.path("avail").asText("UNKNOWN");
                    String currency = sel == null ? "UZS" : sel.path("c").asText("UZS");
                    CardItem item = new CardItem(0, s.path("title").asText("?"), s.path("variant").asText(null),
                            Shops.name(s.path("domain").asText()), s.path("nurl").asText(), thumbs.get(s.path("image").asText(null)),
                            old, price, currency, nasiya, false, null, false, false, "OUT_OF_STOCK".equals(avail));
                    byte[] png = renderer.product(new CardRenderer.ProductCard(item, List.of(), List.of(), null, null, null,
                            ruleLabel(s), avail, "now",
                            new CardRenderer.Footer("Price Monitor  ·  preview", "tap Track to start watching")));
                    long id = tg.sendPhoto(user, png, "preview.png", Msg.fitCaption(cardText(s)), cardKeyboard(s));
                    tg.deleteMessage(user, msgId);
                    s.put("msg", id);
                    save(user, "CONFIRM", s);
                } catch (Exception e) {
                    log.warn("preview card failed, sending text instead", e);
                    textOnly.run();
                }
            });
        } catch (RejectedExecutionException e) {
            textOnly.run();
        }
    }

    private void fill(ObjectNode s, Extraction ex, String nurl) {
        s.put("nurl", nurl);
        s.put("domain", Shops.baseDomain(UrlTools.host(nurl)));
        s.put("title", ex.title);
        if (ex.variant != null) s.put("variant", ex.variant);
        if (ex.imageUrl != null) s.put("image", ex.imageUrl);
        if (ex.nasiya3mMonthly != null) s.put("nasiya", ex.nasiya3mMonthly.toPlainString());
        if (ex.nasiya3mTotal != null) s.put("nasiyaTotal", ex.nasiya3mTotal.toPlainString());
        if (ex.nasiyaProvider != null) s.put("nasiyaProvider", ex.nasiyaProvider);
        s.put("avail", ex.availability.name());
        if (ex.gtin != null) s.put("gtin", ex.gtin);
        if (ex.mpn != null) s.put("mpn", ex.mpn);
        ArrayNode cands = s.putArray("cands");
        for (Candidate c : ex.candidates) {
            cands.addObject().put("a", c.amount().toPlainString()).put("c", c.currency()).put("k", c.kind().name())
                    .put("m", c.method()).put("r", c.rawText()).put("f", c.confidence()).put("l", c.label());
        }
        // best guess = first CASH candidate (candidates are sorted cash-first by confidence)
        int sel = -1;
        for (int i = 0; i < cands.size(); i++) if (cands.get(i).path("k").asText().equals("CASH")) { sel = i; break; }
        s.put("sel", sel);
    }

    private void addManualCandidate(ObjectNode s, BigDecimal v) {
        ArrayNode cands = s.has("cands") ? (ArrayNode) s.get("cands") : s.putArray("cands");
        cands.insertObject(0).put("a", v.toPlainString()).put("c", "UZS").put("k", "CASH").put("m", "manual")
                .put("r", "entered by user").put("f", 1.0);
        s.put("sel", 0);
        s.put("manual", true);
    }

    // =====================================================================================================
    // card text and keyboard
    // =====================================================================================================
    String cardText(ObjectNode s) {
        StringBuilder sb = new StringBuilder();
        String link = s.path("nurl").asText(s.path("url").asText(""));
        sb.append("<b><a href=\"").append(Msg.esc(link)).append("\">").append(Msg.esc(s.path("title").asText("?"))).append("</a></b>\n");
        if (s.hasNonNull("variant")) sb.append(Msg.esc(s.get("variant").asText())).append('\n');
        String avail = s.path("avail").asText("UNKNOWN");
        sb.append("🏪 ").append(Msg.esc(Shops.name(s.path("domain").asText()))).append(" · ")
                .append(avail.equals("IN_STOCK") ? "✅ In stock" : avail.equals("OUT_OF_STOCK") ? "⛔ Out of stock" : "Availability unknown")
                .append('\n');
        JsonNode sel = selected(s);
        if (sel != null) {
            sb.append("💰 <b>").append(Fmt.text(new BigDecimal(sel.get("a").asText()))).append(' ')
                    .append(Fmt.unit(sel.path("c").asText())).append("</b> <i>(").append(sel.path("m").asText());
            if (sel.path("f").asDouble() < CONFIDENT) sb.append(", low confidence");
            sb.append(")</i>\n");
        } else {
            if ("OUT_OF_STOCK".equals(s.path("avail").asText())) sb.append("💰 ").append(msg.t("sold_out_no_price")).append('\n');
            else sb.append("💰 ").append(msg.t("no_price", s.path("cands").size() == 0 ? msg.t("needs_adapter") : "")).append('\n');
        }
        sb.append("💳 Nasiya 3 oy: ").append(s.hasNonNull("nasiya")
                ? Fmt.text(new BigDecimal(s.get("nasiya").asText())) + " so'm/oy" : "—").append('\n');
        sb.append("⚙️ Rule: ").append(Msg.esc(ruleLabel(s)));
        return sb.toString();
    }

    private String ruleLabel(ObjectNode s) {
        Product tmp = new Product();
        tmp.ruleMode = RuleMode.valueOf(s.path("rule").asText("ANY_DROP"));
        tmp.ruleValue = s.hasNonNull("rv") ? new BigDecimal(s.get("rv").asText()) : null;
        return RuleText.of(tmp);
    }

    ArrayNode cardKeyboard(ObjectNode s) {
        int v = s.path("v").asInt();
        JsonNode sel = selected(s);
        Kb kb = Kb.create();
        boolean confident = sel != null && sel.path("f").asDouble() >= CONFIDENT;
        if (sel != null) {
            kb.row().cb("✅ Track " + Fmt.text(new BigDecimal(sel.get("a").asText())) + " " + Fmt.unit(sel.path("c").asText()),
                    "a:" + v + ":t");
        } else if ("OUT_OF_STOCK".equals(s.path("avail").asText())) {
            // sold out and the shop hides the price: track availability now, the price is picked up when it returns
            kb.row().cb("🔔 Notify me when it's back", "a:" + v + ":ta");
        }
        if (!confident) {
            // low confidence or nothing found: show candidates directly
            addCandidateRows(kb, s, v, 5);
            kb.row().cb("✍️ Enter price", "a:" + v + ":m");
        } else {
            kb.row().cb("Other price", "a:" + v + ":o");
        }
        kb.row().cb("⚙️ Rule", "a:" + v + ":r").cb("✖ Cancel", "a:" + v + ":x");
        String link = s.path("nurl").asText(s.path("url").asText(""));
        if (link.startsWith("https://") || link.startsWith("http://")) {
            kb.row().url("🔗 Open in " + Shops.name(s.path("domain").asText()), link);
        }
        return kb.build();
    }

    private void addCandidateRows(Kb kb, ObjectNode s, int v, int max) {
        JsonNode cands = s.path("cands");
        int shown = 0;
        for (int i = 0; i < cands.size() && shown < max; i++) {
            JsonNode c = cands.get(i);
            if (i == s.path("sel").asInt(-1)) continue;
            String kind = switch (c.path("k").asText()) {
                case "CASH" -> "cash";
                case "INSTALLMENT_MONTHLY" -> "monthly";
                case "OLD_PRICE" -> "old price";
                default -> c.path("k").asText().toLowerCase();
            };
            kb.row().cb((i + 1) + ". " + Fmt.text(new BigDecimal(c.get("a").asText())) + " · " + kind + " · " + c.path("m").asText(),
                    "a:" + v + ":c:" + i);
            shown++;
        }
    }

    private static JsonNode selected(ObjectNode s) {
        int sel = s.path("sel").asInt(-1);
        JsonNode cands = s.path("cands");
        return sel >= 0 && sel < cands.size() ? cands.get(sel) : null;
    }

    // =====================================================================================================
    // callbacks
    // =====================================================================================================
    /** Handles "a:v:action[:arg]". Returns a toast text (or null). */
    public String onCallback(long user, long chatId, long messageId, String data) throws TelegramException {
        String[] p = data.split(":");
        Optional<MiscRepo.Conversation> conv = misc.conversation(user, System.currentTimeMillis());
        if (conv.isEmpty() || p.length < 3) return msg.t("stale");
        ObjectNode s = parse(conv.get().payload());
        if (s.path("v").asInt() != Integer.parseInt(p[1])) return msg.t("stale");
        String action = p[2];
        int v = s.path("v").asInt();
        switch (action) {
            case "t", "ta" -> {
                if (action.equals("t") && selected(s) == null) return "Choose a price first";
                if (action.equals("ta")) s.put("sel", -1); // availability only: no price yet
                // the same link may have been saved meanwhile (sent twice, both previews tapped)
                Optional<Product> dup = products.findByUrl(user, s.path("nurl").asText());
                if (dup.isPresent()) {
                    misc.clearConversation(user);
                    tg.editMessageText(chatId, messageId, msg.t("already_tracked", dup.get().id),
                            Kb.create().cb("📦 Open #" + dup.get().id, "pp:" + dup.get().id).build(), null);
                    return "Already tracked";
                }
                Product saved = saveProduct(user, s);
                misc.clearConversation(user);
                String text = msg.t("saved", saved.id, Msg.esc(saved.title), Msg.esc(RuleText.of(saved)));
                if (saved.availability == Availability.OUT_OF_STOCK) text += "\n" + msg.t("saved_out_of_stock");
                tg.editMessageText(chatId, messageId, text,
                        Kb.create().cb("📦 Open #" + saved.id, "pp:" + saved.id).cb("📋 All products", "pl:0").build(),
                        saved.imageUrl);
                afterSave(user, saved, s);
                return "Tracking";
            }
            case "o" -> {
                Kb kb = Kb.create();
                addCandidateRows(kb, s, v, 8);
                kb.row().cb("✍️ Enter price", "a:" + v + ":m").cb("◀ Back", "a:" + v + ":b");
                tg.editMessageText(chatId, messageId, cardText(s) + "\n\n" + msg.t("choose_candidate"), kb.build(),
                        s.path("image").asText(null));
                return null;
            }
            case "c" -> {
                int i = Integer.parseInt(p[3]);
                JsonNode c = s.path("cands").get(i);
                if (c == null) return msg.t("stale");
                if (!"CASH".equals(c.path("k").asText())) {
                    // the user explicitly says this is the cash price: allowed, but recorded as their choice
                    ((ObjectNode) c).put("k", CandidateKind.CASH.name()).put("f", 0.9).put("m", c.path("m").asText() + "+user");
                }
                s.put("sel", i);
                save(user, "CONFIRM", s);
                tg.editMessageText(chatId, messageId, cardText(s), cardKeyboard(s), s.path("image").asText(null));
                return null;
            }
            case "b" -> {
                tg.editMessageText(chatId, messageId, cardText(s), cardKeyboard(s), s.path("image").asText(null));
                return null;
            }
            case "m" -> {
                save(user, "AWAIT_MANUAL", s);
                tg.sendMessage(chatId, msg.t("manual_prompt"));
                return null;
            }
            case "r" -> {
                tg.editMessageText(chatId, messageId, cardText(s) + "\n\n" + msg.t("rule_prompt"),
                        Kb.create().row().cb("Any drop", "a:" + v + ":rm:ANY_DROP").cb("Fixed amount", "a:" + v + ":rm:FIXED")
                                .row().cb("Percent", "a:" + v + ":rm:PERCENT").cb("Target price", "a:" + v + ":rm:TARGET")
                                .row().cb("◀ Back", "a:" + v + ":b").build(), s.path("image").asText(null));
                return null;
            }
            case "rm" -> {
                RuleMode mode = RuleMode.valueOf(p[3]);
                if (mode == RuleMode.ANY_DROP) {
                    s.put("rule", mode.name()).remove("rv");
                    save(user, "CONFIRM", s);
                    tg.editMessageText(chatId, messageId, cardText(s), cardKeyboard(s), s.path("image").asText(null));
                    return "Any drop";
                }
                save(user, "AWAIT_RULE:" + mode.name(), s);
                tg.sendMessage(chatId, msg.t(switch (mode) {
                    case FIXED -> "rule_value_fixed";
                    case PERCENT -> "rule_value_percent";
                    default -> "rule_value_target";
                }));
                return null;
            }
            case "x" -> {
                misc.clearConversation(user);
                tg.editMessageText(chatId, messageId, msg.t("cancelled"), null, null);
                continueBulk(user, s);
                return null;
            }
            default -> {
                return msg.t("stale");
            }
        }
    }

    private Product saveProduct(long user, ObjectNode s) {
        JsonNode sel = selected(s);
        long now = System.currentTimeMillis();
        Product p = new Product();
        p.ownerUserId = user;
        p.originalUrl = s.path("url").asText();
        p.normalizedUrl = s.path("nurl").asText();
        p.domain = s.path("domain").asText();
        p.title = s.path("title").asText();
        p.variantLabel = s.path("variant").asText(null);
        p.imageUrl = s.path("image").asText(null);
        // sel == null: sold out with no price shown → availability-only tracking. The first price seen when it is back
        // becomes the reference, and the back-in-stock alert fires on that check.
        BigDecimal amount = sel == null ? null : new BigDecimal(sel.get("a").asText());
        String cur = sel == null ? "UZS" : sel.path("c").asText("UZS");
        p.currency = cur.equals("UNKNOWN") ? "UZS" : cur;
        String method = sel == null ? "availability" : sel.path("m").asText();
        p.extractionMethod = method;
        p.candidateKind = CandidateKind.CASH.name();
        p.offerKey = sel == null || method.equals("manual") ? null
                : method + "|" + sel.path("k").asText() + (sel.hasNonNull("l") ? "|" + sel.get("l").asText() : "");
        p.confidence = sel == null ? BigDecimal.ZERO : BigDecimal.valueOf(sel.path("f").asDouble()).min(BigDecimal.ONE);
        p.ruleMode = RuleMode.valueOf(s.path("rule").asText("ANY_DROP"));
        p.ruleValue = s.hasNonNull("rv") ? new BigDecimal(s.get("rv").asText()) : null;
        p.referencePrice = amount;
        p.lastPrice = amount;
        p.targetArmed = p.ruleMode != RuleMode.TARGET || p.ruleValue == null || amount == null || amount.compareTo(p.ruleValue) > 0;
        p.nasiya3mMonthly = s.hasNonNull("nasiya") ? new BigDecimal(s.get("nasiya").asText()) : null;
        p.nasiya3mTotal = s.hasNonNull("nasiyaTotal") ? new BigDecimal(s.get("nasiyaTotal").asText()) : null;
        p.nasiyaProvider = s.path("nasiyaProvider").asText(null);
        p.availability = Availability.valueOf(s.path("avail").asText("UNKNOWN"));
        p.gtin = s.path("gtin").asText(null);
        p.mpn = s.path("mpn").asText(null);
        p.unchangedSince = now;
        p.lastCheckedAt = now;
        p.lastSuccessAt = now;
        p.nextCheckAt = interval.nextCheck(p, now);
        products.insert(p);
        if (amount == null) {
            observations.insert(p.id, now, ObsStatus.UNAVAILABLE, null, null, null, Availability.OUT_OF_STOCK.name(),
                    method, null, "OUT_OF_STOCK");
        } else {
            observations.insert(p.id, now, ObsStatus.OK, amount, p.currency, p.nasiya3mMonthly, p.availability.name(),
                    method, sel.path("r").asText(null), null);
        }
        if (p.availability == Availability.OUT_OF_STOCK) log.info("product {} added while out of stock: will alert when it is back", p.id);
        log.info("product added id={} domain={}", p.id, p.domain);
        return p;
    }

    private void afterSave(long user, Product saved, ObjectNode s) throws TelegramException {
        groups.similar(saved).ifPresent(o -> {
            try {
                tg.sendMessage(user, msg.t("group_ask", o.id, Msg.esc(o.title)),
                        Kb.create().cb("Yes, group", "gy:" + saved.id + ":" + o.id).cb("No", "gn").build(), null);
            } catch (TelegramException e) {
                log.warn("group ask failed: {}", e.getMessage());
            }
        });
        continueBulk(user, s);
    }

    private void continueBulk(long user, ObjectNode s) throws TelegramException {
        JsonNode q = s.path("queue");
        if (q.isArray() && q.size() > 0) {
            ObjectNode b = json.createObjectNode();
            b.set("queue", q);
            save(user, "BULK_REVIEW", b);
            tg.sendMessage(user, "Next item to review (" + q.size() + " left)", Kb.create().cb("▶ Review next", "br").build(), null);
        }
    }

    // =====================================================================================================
    // bulk
    // =====================================================================================================
    private void startBulk(long user, List<String> urls) throws TelegramException {
        long msgId = tg.sendMessage(user, msg.t("bulk_started", urls.size()));
        try {
            workers.fetch.execute(() -> runBulk(user, urls, msgId));
        } catch (RejectedExecutionException e) {
            tg.editMessageText(user, msgId, "⏳ Busy right now — please send the links again in a minute.", null, null);
        }
    }

    private void runBulk(long user, List<String> urls, long msgId) {
        int added = 0, unsupported = 0;
        List<String> review = new ArrayList<>();
        List<Long> dupIds = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>(); // the same link twice in one message
        for (String url : urls) {
            try {
                if (!seen.add(UrlTools.normalize(url))) continue;
                Optional<Product> known = products.findByUrl(user, UrlTools.normalize(url));
                if (known.isPresent()) { dupIds.add(known.get().id); continue; }
                Fetched f = fetchAndExtract(url);
                if (f.extraction() == null) {
                    if (f.result().status() == FetchResult.Status.UNSAFE) unsupported++;
                    else review.add(url);
                    continue;
                }
                Extraction ex = f.extraction();
                String nurl = UrlTools.normalize(ex.finalUrl);
                Optional<Product> knownFinal = products.findByUrl(user, nurl);
                if (knownFinal.isPresent()) { if (!dupIds.contains(knownFinal.get().id)) dupIds.add(knownFinal.get().id); continue; }
                if (!nurl.equals(UrlTools.normalize(url)) && !seen.add(nurl)) continue;
                Optional<Candidate> best = ex.bestCash();
                if (best.isPresent() && best.get().confidence() >= 0.8) {
                    ObjectNode s = json.createObjectNode();
                    s.put("url", url).put("rule", RuleMode.ANY_DROP.name());
                    fill(s, ex, nurl);
                    saveProduct(user, s);
                    added++;
                } else if (ex.candidates.isEmpty()) {
                    unsupported++;
                } else {
                    review.add(url);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                log.warn("bulk add failed for one url", e);
                unsupported++;
            }
        }
        try {
            Kb kb = Kb.create();
            if (!review.isEmpty()) {
                ObjectNode b = json.createObjectNode();
                ArrayNode q = b.putArray("queue");
                review.forEach(q::add);
                save(user, "BULK_REVIEW", b);
                kb.cb("🔎 Review", "br");
            }
            kb.cb("📋 All products", "pl:0");
            String summary = msg.t("bulk_summary", added, review.size(), unsupported);
            if (!dupIds.isEmpty()) {
                StringBuilder ids = new StringBuilder();
                for (Long id : dupIds) ids.append(ids.length() == 0 ? "" : ", ").append('#').append(id);
                summary += "\n" + msg.t("bulk_already", dupIds.size(), ids);
            }
            tg.editMessageText(user, msgId, summary, kb.build(), null);
        } catch (TelegramException e) {
            log.warn("bulk summary failed: {}", e.getMessage());
        }
    }

    /** "br": pop the next URL from the review queue and run the single flow for it. */
    public void reviewNext(long user) throws TelegramException {
        Optional<MiscRepo.Conversation> conv = misc.conversation(user, System.currentTimeMillis());
        if (conv.isEmpty() || !conv.get().state().equals("BULK_REVIEW")) { tg.sendMessage(user, msg.t("stale")); return; }
        ObjectNode b = parse(conv.get().payload());
        ArrayNode q = (ArrayNode) b.path("queue");
        if (q.isEmpty()) { misc.clearConversation(user); return; }
        String url = q.remove(0).asText();
        misc.clearConversation(user);
        long msgId = tg.sendMessage(user, msg.t("checking"));
        try {
            workers.fetch.execute(() -> {
                try {
                    runSingle(user, url, msgId);
                    // carry the remaining queue in the new CONFIRM state
                    misc.conversation(user, System.currentTimeMillis()).ifPresent(c -> {
                        ObjectNode s = parse(c.payload());
                        s.set("queue", q);
                        save(user, c.state(), s);
                    });
                } catch (Exception e) {
                    log.error("review failed", e);
                }
            });
        } catch (RejectedExecutionException e) {
            tg.editMessageText(user, msgId, "⏳ Busy — tap Review again in a minute.", null, null);
        }
    }

    // =====================================================================================================
    private void save(long user, String state, ObjectNode payload) {
        misc.saveConversation(user, state, payload.toString(), System.currentTimeMillis(), TTL);
    }

    private ObjectNode parse(String payload) {
        try {
            JsonNode n = json.readTree(payload == null ? "{}" : payload);
            return n instanceof ObjectNode o ? o : json.createObjectNode();
        } catch (Exception e) {
            return json.createObjectNode();
        }
    }

    public void startProductRuleEdit(long user, long productId, RuleMode mode) {
        misc.saveConversation(user, "AWAIT_PRULE:" + productId + ":" + mode.name(), "{}", System.currentTimeMillis(), TTL);
    }

    public AppProperties props() { return props; }
}
