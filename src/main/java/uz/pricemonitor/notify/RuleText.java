package uz.pricemonitor.notify;

import uz.pricemonitor.model.Product;
import uz.pricemonitor.render.Fmt;

/** Human-readable rule label. */
public final class RuleText {
    private RuleText() {}

    public static String of(Product p) {
        return switch (p.ruleMode) {
            case ANY_DROP -> "Any drop";
            case FIXED -> "Drop ≥ " + Fmt.text(p.ruleValue) + " " + Fmt.unit(p.currency);
            case PERCENT -> "Drop ≥ " + (p.ruleValue == null ? "—" : p.ruleValue.stripTrailingZeros().toPlainString()) + "%";
            case TARGET -> "Target ≤ " + Fmt.text(p.ruleValue) + " " + Fmt.unit(p.currency);
        };
    }
}
