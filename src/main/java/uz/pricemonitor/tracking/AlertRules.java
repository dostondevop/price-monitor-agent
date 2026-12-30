package uz.pricemonitor.tracking;

import uz.pricemonitor.model.Enums.RuleMode;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Pure alert-rule logic (section 5). Compares against a reference price, not the previous check,
 * so slow drifts are caught and bounce-backs are not reported.
 */
public final class AlertRules {
    private AlertRules() {}

    public record Decision(boolean alert, BigDecimal newReference, boolean newTargetArmed, BigDecimal oldForAlert) {}

    /**
     * @param reference       current reference price (null on the very first successful check)
     * @param previous        previous successful price (used for TARGET)
     * @param current         the new, successfully extracted cash price
     * @param followIncreases reference.followIncreases option
     */
    public static Decision evaluate(RuleMode mode, BigDecimal ruleValue, BigDecimal reference, BigDecimal previous,
                                    BigDecimal current, boolean targetArmed, boolean followIncreases) {
        if (current == null || current.signum() <= 0) {
            throw new IllegalArgumentException("current price must be positive; missing prices are never zero");
        }
        if (reference == null) {
            boolean armed = mode != RuleMode.TARGET || ruleValue == null || current.compareTo(ruleValue) > 0;
            return new Decision(false, current, armed, null);
        }
        switch (mode) {
            case TARGET -> {
                BigDecimal target = ruleValue;
                if (target == null) return new Decision(false, reference, targetArmed, null);
                boolean prevAbove = previous == null || previous.compareTo(target) > 0;
                if (current.compareTo(target) <= 0) {
                    if (targetArmed && prevAbove) {
                        return new Decision(true, current, false, previous != null ? previous : reference);
                    }
                    return new Decision(false, reference, targetArmed, null);
                }
                // above target again: re-arm
                return new Decision(false, followIncreases ? current : reference, true, null);
            }
            case FIXED -> {
                BigDecimal drop = reference.subtract(current);
                if (ruleValue != null && drop.compareTo(ruleValue) >= 0 && drop.signum() > 0) {
                    return new Decision(true, current, targetArmed, reference);
                }
            }
            case PERCENT -> {
                if (ruleValue != null && reference.signum() > 0) {
                    BigDecimal pct = dropPercent(reference, current);
                    if (pct.signum() > 0 && pct.compareTo(ruleValue) >= 0) {
                        return new Decision(true, current, targetArmed, reference);
                    }
                }
            }
            case ANY_DROP -> {
                if (current.compareTo(reference) < 0) return new Decision(true, current, targetArmed, reference);
            }
        }
        BigDecimal newRef = followIncreases && current.compareTo(reference) > 0 ? current : reference;
        return new Decision(false, newRef, targetArmed, null);
    }

    /** (reference − current) / reference × 100, scale 4, HALF_UP. */
    public static BigDecimal dropPercent(BigDecimal reference, BigDecimal current) {
        return reference.subtract(current).multiply(BigDecimal.valueOf(100)).divide(reference, 4, RoundingMode.HALF_UP);
    }

    /** True when two amounts agree within ±0.5% (sanity re-check). */
    public static boolean sameWithinHalfPercent(BigDecimal a, BigDecimal b) {
        if (a == null || b == null || a.signum() == 0) return false;
        BigDecimal diff = a.subtract(b).abs().multiply(BigDecimal.valueOf(1000)).divide(a, 4, RoundingMode.HALF_UP);
        return diff.compareTo(BigDecimal.valueOf(5)) <= 0;
    }
}
