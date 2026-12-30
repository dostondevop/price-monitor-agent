package uz.pricemonitor.tracking;

import org.springframework.stereotype.Component;
import uz.pricemonitor.config.AppProperties;
import uz.pricemonitor.model.Product;

import java.util.concurrent.ThreadLocalRandom;

/** Check interval (optionally adaptive) with ±8% jitter, and a short failure retry (5 → 8 min). */
@Component
public class IntervalPolicy {
    private static final long DAY = 86_400_000L;
    private final AppProperties props;

    public IntervalPolicy(AppProperties props) {
        this.props = props;
    }

    public long baseMinutes(Product p, long now) {
        if (p.checkIntervalMin != null && p.checkIntervalMin > 0) return p.checkIntervalMin;
        long base = props.getIntervalMinutes();
        if (!props.isAdaptiveInterval() || p.unchangedSince == null) return base;
        long unchanged = now - p.unchangedSince;
        if (unchanged >= 30 * DAY) return Math.max(base, 60);
        if (unchanged >= 7 * DAY) return Math.max(base, 30);
        return base;
    }

    public long nextCheck(Product p, long now) {
        return now + jitter(baseMinutes(p, now) * 60_000L);
    }

    /** A failing page is retried every 5 min, then 8 min at most: every product is looked at within 9 minutes. */
    public long backoff(int failCount, long now) {
        long minutes = failCount <= 1 ? 5 : 8;
        return now + jitter(minutes * 60_000L);
    }

    static long jitter(long ms) {
        double f = 0.92 + ThreadLocalRandom.current().nextDouble() * 0.16; // ±8%: 5 min → 4.6–5.4 min
        return (long) (ms * f);
    }
}
