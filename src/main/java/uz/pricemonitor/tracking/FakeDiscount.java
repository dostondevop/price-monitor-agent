package uz.pricemonitor.tracking;

import java.math.BigDecimal;
import java.util.List;

/** Flags "price was raised on <date> before this drop": a rise of ≥10% within the 14 days before the drop. */
public final class FakeDiscount {
    private static final BigDecimal RISE = new BigDecimal("1.10");

    private FakeDiscount() {}

    public record Point(long at, BigDecimal amount) {}

    /**
     * @param history successful prices, oldest first; should include the last point before the 14-day window
     * @param now     time of the drop
     * @return epoch ms of the most recent ≥10% rise inside the window, or null
     */
    public static Long raisedSince(List<Point> history, long now) {
        long windowStart = now - 14L * 86_400_000L;
        Long found = null;
        BigDecimal prev = null;
        for (Point p : history) {
            if (prev != null && p.at() >= windowStart && p.at() <= now
                    && p.amount().compareTo(prev.multiply(RISE)) >= 0) {
                found = p.at();
            }
            prev = p.amount();
        }
        return found;
    }
}
