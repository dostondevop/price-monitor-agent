package uz.pricemonitor.render;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Number formatting: "3 999 000" with a narrow no-break space on cards and a no-break space in Telegram text. */
public final class Fmt {
    public static final char NARROW_NBSP = ' ';
    public static final char NBSP = ' ';
    public static final String MINUS = "−";

    private Fmt() {}

    public static String group(BigDecimal v, char sep) {
        if (v == null) return "—";
        BigDecimal a = v.abs();
        boolean whole = a.stripTrailingZeros().scale() <= 0;
        String digits = whole ? a.setScale(0, RoundingMode.HALF_UP).toPlainString() : a.setScale(2, RoundingMode.HALF_UP).toPlainString();
        String intPart = digits;
        String frac = "";
        int dot = digits.indexOf('.');
        if (dot >= 0) {
            intPart = digits.substring(0, dot);
            frac = "," + digits.substring(dot + 1);
        }
        StringBuilder sb = new StringBuilder();
        int len = intPart.length();
        for (int i = 0; i < len; i++) {
            sb.append(intPart.charAt(i));
            int rem = len - i - 1;
            if (rem > 0 && rem % 3 == 0) sb.append(sep);
        }
        return (v.signum() < 0 ? MINUS : "") + sb + frac;
    }

    public static String card(BigDecimal v) { return group(v, NARROW_NBSP); }

    public static String text(BigDecimal v) { return group(v, NBSP); }

    /** "so'm" for UZS, otherwise the ISO code. */
    public static String unit(String currency) {
        return currency == null || currency.equals("UZS") || currency.equals("UNKNOWN") ? "so'm" : currency;
    }

    /** "−7.0%" from a positive drop percentage. */
    public static String dropPct(BigDecimal pct) {
        return MINUS + pct.setScale(1, RoundingMode.HALF_UP).toPlainString() + "%";
    }

    public static BigDecimal pct(BigDecimal oldV, BigDecimal newV) {
        if (oldV == null || newV == null || oldV.signum() == 0) return BigDecimal.ZERO;
        return oldV.subtract(newV).multiply(BigDecimal.valueOf(100)).divide(oldV, 4, RoundingMode.HALF_UP);
    }
}
