package uz.pricemonitor.tracking;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import uz.pricemonitor.fetch.DomainLimiter;
import uz.pricemonitor.model.Product;
import uz.pricemonitor.store.MiscRepo;
import uz.pricemonitor.store.ProductRepo;
import uz.pricemonitor.support.Workers;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Tick every 30 s: pick up to 4 due products, never overlap the same product, respect per-domain spacing
 * and backoff, detect sleep gaps, and never pretend missed checks happened.
 */
@Component
public class TrackingScheduler {
    private static final Logger log = LoggerFactory.getLogger(TrackingScheduler.class);
    /** Short tick: a shop with many products gets a request every few seconds, not one per tick. */
    public static final long TICK_MS = 1_000;
    private static final long SLEEP_GAP_MS = 60_000;
    /** Longest any active product may go unchecked before the watchdog makes it due. */
    static final long STALE_MS = 9 * 60_000;
    private volatile long lastLoadAt;
    private static final int BATCH = 4;   // checks started per tick (different shops)
    private static final int SCAN = 500;  // due products looked at per tick, oldest first

    private final ProductRepo products;
    private final CheckService checks;
    private final DomainLimiter limiter;
    private final Workers workers;
    private final MiscRepo misc;
    private final Set<Long> inFlight = ConcurrentHashMap.newKeySet();
    private volatile long lastTick;
    private volatile long lastAliveWrite;
    private volatile long lastCheckAt;

    private final long intervalMs;

    public TrackingScheduler(ProductRepo products, CheckService checks, DomainLimiter limiter, Workers workers, MiscRepo misc,
                             uz.pricemonitor.config.AppProperties props) {
        this.intervalMs = props.getIntervalMinutes() * 60_000L;
        this.products = products;
        this.checks = checks;
        this.limiter = limiter;
        this.workers = workers;
        this.misc = misc;
    }

    /** Startup: overdue products are spread across the first 2 minutes (no burst). Returns how many. */
    public int spreadOverdue() {
        long now = System.currentTimeMillis();
        int pulled = products.clampNextCheck(now + intervalMs);
        if (pulled > 0) log.info("{} products were scheduled later than {} min from now; pulled in", pulled, intervalMs / 60_000);
        List<Product> overdue = products.overdue(now);
        for (Product p : overdue) {
            // short spread: the per-shop spacing already prevents a burst, and a long one would push products past 9 min
            products.setNextCheck(p.id, now + 15_000 + ThreadLocalRandom.current().nextLong(120_000));
        }
        return overdue.size();
    }

    public void tick() {
        long now = System.currentTimeMillis();
        try {
            if (lastTick > 0 && now - lastTick > SLEEP_GAP_MS) {
                log.info("resumed after {}m (sleep or pause detected); overdue products drain through normal batches",
                        (now - lastTick) / 60_000);
            }
            lastTick = now;
            if (now - lastAliveWrite > 60_000) {
                misc.putSetting("last_alive_at", String.valueOf(now));
                lastAliveWrite = now;
            }
            if (now - lastLoadAt > 60_000) {
                limiter.setLoad(products.activeCountByDomain(), intervalMs);
                lastLoadAt = now;
                // every product must be looked at: anything idle for 9+ minutes jumps the queue
                List<Long> stale = products.rescueStale(now - STALE_MS, now);
                if (!stale.isEmpty()) log.warn("{} product(s) not checked for {}+ min, checking now: {}", stale.size(),
                        STALE_MS / 60_000, stale);
            }
            // Strictly oldest-first per shop: a product waiting for its shop keeps its place in line (it is not
            // rescheduled), and each shop is offered only its single oldest due product per tick.
            Set<String> offered = new java.util.HashSet<>();
            int started = 0;
            for (Product p : products.due(now, SCAN)) {
                if (started >= BATCH) break;
                if (inFlight.contains(p.id)) continue;
                String domain = DomainLimiter.key(p.normalizedUrl);
                if (!offered.add(domain)) continue;
                if (limiter.tryAcquire(domain, now) != 0) continue;
                started++;
                inFlight.add(p.id);
                try {
                    workers.fetch.execute(() -> {
                        try {
                            checks.check(p);
                            lastCheckAt = System.currentTimeMillis();
                        } catch (Exception e) {
                            log.error("check crashed for product {}", p.id, e);
                        } finally {
                            inFlight.remove(p.id);
                        }
                    });
                } catch (RejectedExecutionException e) {
                    inFlight.remove(p.id);
                    limiter.release(domain, false);
                }
            }
        } catch (Exception e) {
            log.error("scheduler tick failed", e);
        }
    }

    public long lastTick() { return lastTick; }

    public long lastCheckAt() { return lastCheckAt; }
}
