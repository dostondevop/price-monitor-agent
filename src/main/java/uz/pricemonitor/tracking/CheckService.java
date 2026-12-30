package uz.pricemonitor.tracking;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import uz.pricemonitor.compare.GroupService;
import uz.pricemonitor.config.AppProperties;
import uz.pricemonitor.extract.Candidate;
import uz.pricemonitor.extract.Extraction;
import uz.pricemonitor.extract.ExtractorService;
import uz.pricemonitor.fetch.DomainLimiter;
import uz.pricemonitor.fetch.FetchResult;
import uz.pricemonitor.fetch.SafeFetcher;
import uz.pricemonitor.model.Enums.AlertType;
import uz.pricemonitor.model.Enums.Availability;
import uz.pricemonitor.model.Enums.ObsStatus;
import uz.pricemonitor.model.Product;
import uz.pricemonitor.render.Fmt;
import uz.pricemonitor.store.AlertRepo;
import uz.pricemonitor.store.MiscRepo;
import uz.pricemonitor.store.ObservationRepo;
import uz.pricemonitor.store.ProductRepo;
import uz.pricemonitor.telegram.Kb;
import uz.pricemonitor.telegram.Msg;
import uz.pricemonitor.telegram.TelegramApi;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One product check: fetch → extract → (sanity re-check) → rules → observation + pending alerts in one transaction.
 * Failed, blocked, ambiguous or unavailable results never change the reference and never alert.
 */
@Service
public class CheckService {
    private static final Logger log = LoggerFactory.getLogger(CheckService.class);
    private static final long DAY = 86_400_000L;

    private final SafeFetcher fetcher;
    private final ExtractorService extractor;
    private final DomainLimiter limiter;
    private final ProductRepo products;
    private final ObservationRepo observations;
    private final AlertRepo alerts;
    private final MiscRepo misc;
    private final IntervalPolicy interval;
    private final TransactionTemplate tx;
    private final AppProperties props;
    private final TelegramApi tg;
    private final Msg msg;
    private final GroupService groups;

    /** productId → amount seen by the first check that triggered a sanity re-check. */
    private final Map<Long, BigDecimal> recheck = new ConcurrentHashMap<>();

    public CheckService(SafeFetcher fetcher, ExtractorService extractor, DomainLimiter limiter, ProductRepo products,
                        ObservationRepo observations, AlertRepo alerts, MiscRepo misc, IntervalPolicy interval,
                        TransactionTemplate tx, AppProperties props, TelegramApi tg, Msg msg, GroupService groups) {
        this.fetcher = fetcher;
        this.extractor = extractor;
        this.limiter = limiter;
        this.products = products;
        this.observations = observations;
        this.alerts = alerts;
        this.misc = misc;
        this.interval = interval;
        this.tx = tx;
        this.props = props;
        this.tg = tg;
        this.msg = msg;
        this.groups = groups;
    }

    /** Runs on a fetch thread. The caller already holds the domain slot; it is released here. */
    public void check(Product p) {
        String domain = DomainLimiter.key(p.normalizedUrl);
        FetchResult r;
        try {
            r = fetcher.page(p.normalizedUrl);
        } catch (RuntimeException e) {
            limiter.release(domain, false);
            log.warn("fetch crashed product={} url={}", p.id, p.originalUrl, e);
            failure(p, System.currentTimeMillis(), ObsStatus.FAILED, "FETCH_ERROR");
            return;
        }
        limiter.release(domain, r.status() == FetchResult.Status.BLOCKED);
        long now = System.currentTimeMillis();
        if (r.ok()) log.info("check product={} domain={} status=OK ms={}", p.id, domain, r.millis());
        else log.warn("check FAILED product={} url={} status={} http={} error={} final={} ms={}", p.id, p.originalUrl, r.status(),
                r.httpStatus(), r.error(), r.finalUrl(), r.millis());

        if (!r.ok()) {
            ObsStatus st = switch (r.status()) {
                case BLOCKED -> ObsStatus.BLOCKED;
                case NOT_FOUND -> ObsStatus.UNAVAILABLE;
                default -> ObsStatus.FAILED;
            };
            failure(p, now, st, r.status().name());
            return;
        }
        Extraction ex;
        try {
            ex = extractor.extract(r);
        } catch (Exception e) {
            log.warn("extract failed product={} url={}", p.id, p.originalUrl, e);
            failure(p, now, ObsStatus.FAILED, "PARSE_ERROR");
            return;
        }
        process(p, ex, now);
    }

    void process(Product p, Extraction ex, long now) {
        Candidate c = ex.matching(p.offerKey).orElse(null);
        if (c == null) {
            if (ex.availability == Availability.OUT_OF_STOCK) {
                unavailable(p, now, null, ex);
            } else {
                log.warn("check product={} found NO PRICE on {} (title=\"{}\", {} candidates)", p.id, p.originalUrl, ex.title,
                        ex.candidates.size());
                failure(p, now, ObsStatus.FAILED, "NO_PRICE");
            }
            return;
        }
        // Currency change → pause comparisons and ask the user once.
        if (!"UNKNOWN".equals(c.currency()) && !"UNKNOWN".equals(p.currency) && !c.currency().equals(p.currency)) {
            observations.insert(p.id, now, ObsStatus.SUSPECT, c.amount(), c.currency(), null, ex.availability.name(),
                    c.method(), c.rawText(), "CURRENCY_CHANGED");
            p.enabled = false;
            p.pausedReason = "currency changed to " + c.currency();
            p.lastCheckedAt = now;
            products.update(p);
            notifyOnce("currency:" + p.id, p.ownerUserId, msg.t("currency_changed", p.id, Msg.esc(p.title), c.currency(), p.currency), null);
            return;
        }
        if (ex.availability == Availability.OUT_OF_STOCK) {
            unavailable(p, now, c, ex);
            return;
        }

        BigDecimal amount = c.amount();
        boolean methodChanged = p.offerKey != null && !p.offerKey.equals(c.offerKey());
        BigDecimal base = p.lastPrice != null ? p.lastPrice : p.referencePrice;
        boolean bigDrop = base != null && base.signum() > 0 && amount.compareTo(base) < 0
                && AlertRules.dropPercent(base, amount).compareTo(BigDecimal.valueOf(props.getSanityDropPercent())) > 0;
        BigDecimal first = recheck.remove(p.id);
        if (first == null && (bigDrop || methodChanged)) {
            recheck.put(p.id, amount);
            p.lastCheckedAt = now;
            p.nextCheckAt = now + 120_000; // sanity re-check after 2 minutes
            products.update(p);
            log.info("sanity re-check scheduled product={} amount={} methodChanged={}", p.id, amount, methodChanged);
            return;
        }
        if (first != null && !AlertRules.sameWithinHalfPercent(first, amount)) {
            long obsId = observations.insert(p.id, now, ObsStatus.SUSPECT, amount, c.currency(), ex.nasiya3mMonthly,
                    ex.availability.name(), c.method(), c.rawText(), "RECHECK_MISMATCH");
            p.lastCheckedAt = now;
            p.nextCheckAt = interval.nextCheck(p, now);
            products.update(p);
            askSuspect(p, obsId, base, amount);
            return;
        }
        applyPrice(p, ex, c, amount, now, null);
    }

    /** Records an OK observation, evaluates rules and inserts alerts in one transaction. */
    void applyPrice(Product p, Extraction ex, Candidate c, BigDecimal amount, long now, Long existingObsId) {
        Availability prevAv = p.availability;
        Availability newAv = ex == null ? p.availability
                : (ex.availability == Availability.UNKNOWN ? Availability.IN_STOCK : ex.availability);
        BigDecimal prevPrice = p.lastPrice;
        BigDecimal nasiya = ex == null ? p.nasiya3mMonthly : ex.nasiya3mMonthly;
        BigDecimal nasiyaTotal = ex == null ? p.nasiya3mTotal : ex.nasiya3mTotal;
        BigDecimal prevNasiyaTotal = p.nasiya3mTotal;

        tx.executeWithoutResult(s -> {
            long obsId = existingObsId != null ? existingObsId
                    : observations.insert(p.id, now, ObsStatus.OK, amount, c == null ? p.currency : c.currency(), nasiya,
                    newAv.name(), c == null ? "manual" : c.method(), c == null ? null : c.rawText(), null);
            if (existingObsId != null) observations.setStatus(existingObsId, ObsStatus.OK);

            AlertRules.Decision d = AlertRules.evaluate(p.ruleMode, p.ruleValue, p.referencePrice, prevPrice, amount,
                    p.targetArmed, props.isReferenceFollowIncreases());
            if (d.alert()) {
                BigDecimal low = observations.minOkSince(p.id, now - 30 * DAY);
                low = low == null || amount.compareTo(low) < 0 ? amount : low;
                Long fake = fakeDiscount(p.id, now);
                alerts.insert(p.ownerUserId, p.id, obsId, AlertType.PRICE_DROP, d.oldForAlert(), amount, low, fake,
                        p.id + ":" + obsId + ":" + AlertType.PRICE_DROP);
            }
            if (prevAv == Availability.OUT_OF_STOCK && newAv == Availability.IN_STOCK) {
                alerts.insert(p.ownerUserId, p.id, obsId, AlertType.BACK_IN_STOCK, null, amount, null, null,
                        p.id + ":" + obsId + ":" + AlertType.BACK_IN_STOCK);
            }
            if (p.alertOnNasiya && nasiyaTotal != null && prevNasiyaTotal != null && nasiyaTotal.compareTo(prevNasiyaTotal) < 0) {
                alerts.insert(p.ownerUserId, p.id, obsId, AlertType.NASIYA_DROP, prevNasiyaTotal, nasiyaTotal, null, null,
                        p.id + ":" + obsId + ":" + AlertType.NASIYA_DROP);
            }
            // Good 3-month nasiya (0% or a small markup): checked on every check and told on its own (not merged into
            // the digest) whenever it starts or its cash price / nasiya total differs from the last one told.
            // null = no nasiya shown this check, so the previous state stands.
            Boolean deal = newAv == Availability.IN_STOCK
                    ? NasiyaDeal.isDeal(amount, nasiya, nasiyaTotal, props.getNasiyaDealMaxMarkupPercent()) : null;
            String dealKey = "deal:" + p.id;
            if (Boolean.TRUE.equals(deal)) {
                BigDecimal total = NasiyaDeal.total(nasiya, nasiyaTotal);
                String sig = amount.stripTrailingZeros().toPlainString() + "|" + total.stripTrailingZeros().toPlainString();
                String prev = misc.setting(dealKey).orElse(null); // "cash|total|toldAt"
                if (prev != null && !prev.contains("|")) {
                    misc.putSetting(dealKey, sig + "|" + prev); // told before this format existed: just remember it
                } else if (prev == null || !prev.startsWith(sig + "|")) {
                    Long prevToldAt = prev == null ? null : parseToldAt(prev);
                    // fake_discount_since carries "previous deal told at" so the message can say it changed
                    alerts.insert(p.ownerUserId, p.id, obsId, AlertType.NASIYA_DEAL, total, amount, nasiya, prevToldAt,
                            p.id + ":" + obsId + ":" + AlertType.NASIYA_DEAL);
                    misc.putSetting(dealKey, sig + "|" + now);
                    log.info("nasiya deal {} product={} cash={} nasiya3m={} total={} markup={}%", prev == null ? "new" : "changed",
                            p.id, amount, nasiya, total, NasiyaDeal.markupPercent(amount, total));
                }
            } else if (Boolean.FALSE.equals(deal) && misc.setting(dealKey).isPresent()) {
                misc.deleteSetting(dealKey); // the deal ended; the next one is told again
            }
            if (prevPrice == null || prevPrice.compareTo(amount) != 0) p.unchangedSince = now;
            p.referencePrice = d.newReference();
            p.targetArmed = d.newTargetArmed();
            p.lastPrice = amount;
            p.availability = newAv;
            p.nasiya3mMonthly = nasiya;
            p.nasiya3mTotal = nasiyaTotal;
            if (c != null) {
                if (p.offerKey == null) p.offerKey = c.offerKey();
                p.extractionMethod = c.method();
                p.candidateKind = c.kind().name();
            }
            if (ex != null && p.imageUrl == null) p.imageUrl = ex.imageUrl;
            p.lastCheckedAt = now;
            p.lastSuccessAt = now;
            p.failCount = 0;
            p.nextCheckAt = interval.nextCheck(p, now);
            products.update(p);
        });
        if (p.groupId != null) {
            try {
                groups.checkCheapest(p.groupId);
            } catch (Exception e) {
                log.warn("cheapest check failed for group {}", p.groupId, e);
            }
        }
    }

    private Long fakeDiscount(long productId, long now) {
        List<FakeDiscount.Point> pts = new ArrayList<>();
        observations.lastOkBefore(productId, now - 14 * DAY).ifPresent(o -> pts.add(new FakeDiscount.Point(o.observedAt(), o.amount())));
        for (ObservationRepo.Observation o : observations.okSince(productId, now - 14 * DAY)) {
            pts.add(new FakeDiscount.Point(o.observedAt(), o.amount()));
        }
        // exclude the drop itself (last point) from rise detection
        if (!pts.isEmpty()) pts.remove(pts.size() - 1);
        return FakeDiscount.raisedSince(pts, now);
    }

    private void unavailable(Product p, long now, Candidate c, Extraction ex) {
        observations.insert(p.id, now, ObsStatus.UNAVAILABLE, c == null ? null : c.amount(), c == null ? null : c.currency(),
                null, Availability.OUT_OF_STOCK.name(), c == null ? null : c.method(), null, "OUT_OF_STOCK");
        p.availability = Availability.OUT_OF_STOCK;
        p.lastCheckedAt = now;
        p.lastSuccessAt = now;
        p.failCount = 0;
        if (p.imageUrl == null && ex != null) p.imageUrl = ex.imageUrl;
        p.nextCheckAt = interval.nextCheck(p, now);
        products.update(p);
    }

    private void failure(Product p, long now, ObsStatus status, String code) {
        observations.insert(p.id, now, status, null, null, null, null, null, null, code);
        p.failCount++;
        p.lastCheckedAt = now;
        p.nextCheckAt = interval.backoff(p.failCount, now);
        products.update(p);
        if (status == ObsStatus.BLOCKED && p.failCount >= 3) {
            notifyOnce("blocked:" + p.id, p.ownerUserId, msg.t("site_blocked_once", p.shopName(), p.id), null);
        }
    }

    private void askSuspect(Product p, long obsId, BigDecimal before, BigDecimal now) {
        String text = msg.t("suspect", p.id, Msg.esc(p.title), before == null ? "—" : Fmt.text(before), Fmt.text(now));
        notifyOnce("suspect:" + p.id + ":" + now.toPlainString(), p.ownerUserId, text,
                Kb.create().cb("✅ It's right", "sy:" + obsId).cb("❌ Ignore", "sn:" + obsId).build());
    }

    /** User confirmed a SUSPECT reading: apply it as a normal successful observation. */
    public boolean confirmSuspect(long obsId, long owner) {
        var obs = observations.find(obsId).orElse(null);
        if (obs == null || obs.status() != ObsStatus.SUSPECT || obs.amount() == null) return false;
        Product p = products.find(obs.productId(), owner).orElse(null);
        if (p == null) return false;
        applyPrice(p, null, null, obs.amount(), System.currentTimeMillis(), obsId);
        return true;
    }

    private static Long parseToldAt(String setting) {
        String[] parts = setting.split("\\|");
        try {
            return parts.length >= 3 ? Long.parseLong(parts[2]) : Long.parseLong(parts[0]); // old format: just a time
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Manual price entry for blocked / JS-only sites. */
    public void manualPrice(Product p, BigDecimal amount) {
        applyPrice(p, null, null, amount, System.currentTimeMillis(), null);
    }

    private void notifyOnce(String key, long chatId, String html, com.fasterxml.jackson.databind.node.ArrayNode kb) {
        String k = "once:" + key;
        if (misc.setting(k).isPresent()) return;
        try {
            tg.sendMessage(chatId, html, kb, null);
            misc.putSetting(k, String.valueOf(System.currentTimeMillis()));
        } catch (TelegramApi.TelegramException e) {
            log.warn("notify failed: {}", e.getMessage());
        }
    }
}
