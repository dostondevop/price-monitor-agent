package uz.pricemonitor.tracking;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * A good 3-month nasiya: paying in 3 monthly instalments costs at most {@code maxMarkupPercent} more than cash
 * (Uzum's usual 3-month plan costs about 12% more). Up to 0.5% over counts as "0%", because shops round the monthly
 * amount. Example: cash 450,000, 3 × 155,000 = 465,000 → +3.3%, a good deal at the default 5% limit.
 */
public final class NasiyaDeal {
    public static final double DEFAULT_MAX_MARKUP = 5.0;
    private static final BigDecimal ZERO_TOLERANCE = new BigDecimal("0.5");
    private static final BigDecimal TOO_LOW = new BigDecimal("0.95");

    private NasiyaDeal() {}

    /** Total of the 3 instalments: the shop's own total when shown, else 3 × monthly. Null when unknown. */
    public static BigDecimal total(BigDecimal monthly, BigDecimal shownTotal) {
        if (shownTotal != null && shownTotal.signum() > 0) return shownTotal;
        if (monthly == null || monthly.signum() <= 0) return null;
        return monthly.multiply(BigDecimal.valueOf(3));
    }

    /** How much more the 3-month total costs than cash, in percent (1 decimal; never negative). */
    public static BigDecimal markupPercent(BigDecimal cash, BigDecimal total) {
        if (cash == null || total == null || cash.signum() <= 0) return null;
        BigDecimal p = total.subtract(cash).multiply(BigDecimal.valueOf(100)).divide(cash, 1, RoundingMode.HALF_UP);
        return p.signum() < 0 ? BigDecimal.ZERO.setScale(1) : p;
    }

    /** True when the markup is so small it is effectively 0% (rounding of the monthly amount). */
    public static boolean isZero(BigDecimal markupPercent) {
        return markupPercent != null && markupPercent.compareTo(ZERO_TOLERANCE) <= 0;
    }

    public static Boolean isDeal(BigDecimal cash, BigDecimal monthly, BigDecimal shownTotal) {
        return isDeal(cash, monthly, shownTotal, DEFAULT_MAX_MARKUP);
    }

    /**
     * TRUE = good deal, FALSE = normal nasiya, null = cannot tell (no nasiya shown on this check, so the previous state
     * stands). A total far below the cash price means the figure is not a 3-month plan (misread), so it is unknown.
     */
    public static Boolean isDeal(BigDecimal cash, BigDecimal monthly, BigDecimal shownTotal, double maxMarkupPercent) {
        BigDecimal t = total(monthly, shownTotal);
        if (cash == null || cash.signum() <= 0 || t == null) return null;
        if (t.compareTo(cash.multiply(TOO_LOW)) < 0) return null;
        BigDecimal limit = BigDecimal.valueOf(Math.max(0.5, maxMarkupPercent));
        return markupPercent(cash, t).compareTo(limit) <= 0;
    }
}
