package uz.pricemonitor.extract;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds a 3-month installment ("nasiya") amount that the shop actually shows.
 * Never derives it from 6/12-month terms or from the cash price.
 */
public final class NasiyaFinder {
    /** "3 oy", "3 oyga", "3 мес", "3 месяца", "x 3", "× 3", "3x". */
    private static final Pattern TERM_3 = Pattern.compile(
            "(?iu)(?<![\\d])(3\\s?-?\\s?(oy|oyga|oylik|мес|месяц|месяца|mes)\\b|[x×х]\\s?3(?![\\d])|(?<![\\d])3\\s?[x×](?![\\w]))");
    private static final Pattern MONTHLY = Pattern.compile(
            "(?iu)(/\\s?oy|oyiga|oyda|/\\s?мес|в\\s?мес|в\\s?месяц|ежемесяч|[x×х]\\s?3|so['ʻ‘’`]?m\\s?/\\s?oy)");
    private static final Pattern OTHER_TERM = Pattern.compile(
            "(?iu)(?<![\\d])(6|9|12|18|24|36)\\s?-?\\s?(oy|мес|месяц|месяцев)\\b|[x×х]\\s?(6|9|12|18|24)(?![\\d])");
    private static final Pattern TOTAL = Pattern.compile("(?iu)(jami|umumiy|итого|всего|общая сумма)");

    private NasiyaFinder() {}

    public record Result(BigDecimal monthly, BigDecimal total, String raw) {}

    /**
     * @param text visible text (whitespace-normalized) of the page or of an installment block
     * @param cash best-guess cash price, used only to reject implausible amounts (may be null)
     */
    public static Optional<Result> find(String text, BigDecimal cash) {
        if (text == null || text.isEmpty()) return Optional.empty();
        String t = MoneyParser.normalizeSpaces(text);
        Matcher m = TERM_3.matcher(t);
        while (m.find()) {
            int from = Math.max(0, m.start() - 90);
            int to = Math.min(t.length(), m.end() + 90);
            String window = t.substring(from, to);
            int markerPos = m.start() - from;
            List<MoneyParser.Hit> hits = MoneyParser.findAll(window);
            MoneyParser.Hit best = null;
            int bestDist = Integer.MAX_VALUE;
            for (MoneyParser.Hit h : hits) {
                if (h.amount().compareTo(BigDecimal.valueOf(1000)) < 0) continue;
                if (!plausibleMonthly(h.amount(), cash)) continue;
                // the amount must not belong to a 6/12-month term sitting closer to it
                String around = window.substring(Math.max(0, h.start() - 25), Math.min(window.length(), h.end() + 25));
                Matcher other = OTHER_TERM.matcher(around);
                if (other.find() && !TERM_3.matcher(around).find()) continue;
                String after = window.substring(h.end(), Math.min(window.length(), h.end() + 20));
                boolean monthlyMarked = MONTHLY.matcher(after).find() || TERM_3.matcher(after).find();
                int dist = Math.abs(h.start() - markerPos);
                if (!monthlyMarked && dist > 45) continue;
                if (dist < bestDist) { best = h; bestDist = dist; }
            }
            if (best != null) {
                BigDecimal total = statedTotal(window, best.amount(), cash);
                String raw = window.substring(Math.max(0, best.start() - 20), Math.min(window.length(), best.end() + 25)).trim();
                return Optional.of(new Result(best.amount(), total, raw));
            }
        }
        return Optional.empty();
    }

    /** A 3-month monthly payment is roughly cash/3 plus a markup: accept 30%..60% of cash. */
    static boolean plausibleMonthly(BigDecimal monthly, BigDecimal cash) {
        if (cash == null || cash.signum() <= 0) return true;
        BigDecimal ratio = monthly.divide(cash, 4, RoundingMode.HALF_UP);
        return ratio.compareTo(new BigDecimal("0.30")) >= 0 && ratio.compareTo(new BigDecimal("0.60")) <= 0;
    }

    /** Only returns a total the shop states next to the 3-month offer, and only if it equals monthly × 3 (±2%). */
    private static BigDecimal statedTotal(String window, BigDecimal monthly, BigDecimal cash) {
        Matcher tm = TOTAL.matcher(window);
        if (!tm.find()) return null;
        String after = window.substring(tm.end(), Math.min(window.length(), tm.end() + 40));
        Optional<MoneyParser.Hit> h = MoneyParser.parse(after);
        if (h.isEmpty()) return null;
        BigDecimal total = h.get().amount();
        BigDecimal expected = monthly.multiply(BigDecimal.valueOf(3));
        BigDecimal diff = total.subtract(expected).abs().divide(expected, 4, RoundingMode.HALF_UP);
        if (diff.compareTo(new BigDecimal("0.02")) > 0) return null;
        if (cash != null && total.compareTo(cash.multiply(new BigDecimal("0.95"))) < 0) return null;
        return total;
    }
}
