package uz.pricemonitor.fetch;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import uz.pricemonitor.config.AppProperties;
import uz.pricemonitor.model.Shops;
import uz.pricemonitor.store.MiscRepo;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Per-domain politeness: one request at a time per domain, at least N seconds between requests,
 * and a domain-wide backoff after 403/429/CAPTCHA. State is mirrored to domain_state.
 */
@Component
public class DomainLimiter {
    private static final Logger log = LoggerFactory.getLogger(DomainLimiter.class);

    private final MiscRepo repo;
    private final long minIntervalMs;
    private final Set<String> busy = new HashSet<>();
    private final Map<String, long[]> state = new HashMap<>(); // {nextAllowedAt, backoffUntil, failures}
    private final Map<String, Long> customInterval = new HashMap<>();

    public DomainLimiter(MiscRepo repo, AppProperties props) {
        this.repo = repo;
        this.minIntervalMs = props.getDomainMinIntervalSec() * 1000L;
        for (MiscRepo.DomainState d : repo.domains()) {
            state.put(d.domain(), new long[]{d.nextAllowedAt(), d.backoffUntil(), d.failures()});
            if (d.minIntervalSec() != null) customInterval.put(d.domain(), d.minIntervalSec() * 1000L);
        }
    }

    /** Never closer than this to the same shop, however many products it has. */
    public static final long FLOOR_MS = 1_500; // ≈200 checks per shop per 5 min; a blocked shop still backs off
    private volatile Map<String, Long> loadGap = Map.of();

    /**
     * Shrinks the gap between requests to a shop with many products so that all of them are checked within the
     * interval (80% of it, leaving room for retries), but never below {@link #FLOOR_MS}. Explicit per-domain
     * intervals are left alone.
     */
    public void setLoad(Map<String, Integer> productsPerDomain, long intervalMs) {
        Map<String, Long> m = new HashMap<>();
        productsPerDomain.forEach((d, n) -> {
            if (d == null || n == null || n <= 0) return;
            long gap = Math.max(FLOOR_MS, (long) (intervalMs * 0.8 / n));
            m.put(key(d), gap);
            if (gap == FLOOR_MS && (long) n * FLOOR_MS > intervalMs) {
                log.warn("{} has {} products: checking each one takes ~{} min instead of {}", d, n,
                        (n * FLOOR_MS) / 60_000 + 1, intervalMs / 60_000);
            }
        });
        loadGap = m;
    }

    long gapFor(String domain) {
        Long custom = customInterval.get(domain);
        if (custom != null) return custom;
        Long load = loadGap.get(domain);
        return load == null ? minIntervalMs : Math.min(minIntervalMs, load);
    }

    public static String key(String hostOrUrl) {
        String h = hostOrUrl.contains("://") ? UrlTools.host(hostOrUrl) : hostOrUrl;
        return Shops.baseDomain(h);
    }

    /** Returns 0 when the slot was taken, otherwise the epoch ms when the domain will be available. */
    public synchronized long tryAcquire(String domain, long now) {
        long[] s = state.computeIfAbsent(domain, d -> new long[3]);
        long availableAt = Math.max(s[0], s[1]);
        if (busy.contains(domain)) return Math.max(availableAt, now + 5_000);
        if (availableAt > now) return availableAt;
        busy.add(domain);
        return 0;
    }

    /** Blocking acquire for user-initiated fetches (add flow). Gives up after maxWaitMs. */
    public boolean acquire(String domain, long maxWaitMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + maxWaitMs;
        while (true) {
            long now = System.currentTimeMillis();
            long at = tryAcquire(domain, now);
            if (at == 0) return true;
            if (at > deadline) return false;
            Thread.sleep(Math.max(200, Math.min(at - now, 2_000)));
        }
    }

    public boolean inBackoff(String domain, long now) {
        synchronized (this) {
            long[] s = state.get(domain);
            return s != null && s[1] > now;
        }
    }

    public synchronized void release(String domain, boolean blocked) {
        busy.remove(domain);
        long now = System.currentTimeMillis();
        long[] s = state.computeIfAbsent(domain, d -> new long[3]);
        s[0] = now + gapFor(domain);
        if (blocked) {
            s[2] = s[2] + 1;
            long backoffMin = Math.min(240, 15L << Math.min(4, s[2] - 1)); // 15, 30, 60, 120, 240 min
            s[1] = now + backoffMin * 60_000L;
            log.warn("Domain {} blocked us; backing off {} min", domain, backoffMin);
        } else {
            s[2] = 0;
        }
        try {
            repo.saveDomain(domain, s[0], s[1], (int) s[2]);
        } catch (Exception e) {
            log.warn("domain_state save failed: {}", e.getMessage());
        }
    }
}
