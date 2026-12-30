package uz.pricemonitor.tracking;

import org.junit.jupiter.api.Test;
import uz.pricemonitor.model.Enums.RuleMode;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Worked examples from section 5 of the spec. */
class AlertRulesTest {
    private static BigDecimal bd(long v) { return BigDecimal.valueOf(v); }

    @Test
    void fixedAmountAlertsAndResetsReference() {
        var d = AlertRules.evaluate(RuleMode.FIXED, bd(20_000), bd(1_000_000), bd(1_000_000), bd(970_000), true, false);
        assertTrue(d.alert());
        assertEquals(bd(970_000), d.newReference());
        assertEquals(bd(1_000_000), d.oldForAlert());
    }

    @Test
    void percentUsesScale4HalfUp() {
        var d = AlertRules.evaluate(RuleMode.PERCENT, new BigDecimal("2"), bd(1_000_000), null, bd(975_000), true, false);
        assertTrue(d.alert()); // 2.5% ≥ 2%
        assertEquals(new BigDecimal("2.5000"), AlertRules.dropPercent(bd(1_000_000), bd(975_000)));
    }

    @Test
    void slowDriftIsCaughtAgainstReference() {
        BigDecimal ref = bd(1_000_000);
        BigDecimal prev = ref;
        int alertAt = -1;
        long[] prices = {990_000, 980_000, 970_000};
        for (int i = 0; i < prices.length; i++) {
            var d = AlertRules.evaluate(RuleMode.FIXED, bd(25_000), ref, prev, bd(prices[i]), true, false);
            if (d.alert()) { alertAt = i; break; }
            ref = d.newReference();
            prev = bd(prices[i]);
        }
        assertEquals(2, alertAt, "alert on the fourth price (970 000), drop 30 000");
    }

    @Test
    void bounceBackIsNotADrop() {
        // 1 000 000 → up to 1 100 000 → back to 1 000 000: reference stays 1 000 000, no alert
        var up = AlertRules.evaluate(RuleMode.ANY_DROP, null, bd(1_000_000), bd(1_000_000), bd(1_100_000), true, false);
        assertFalse(up.alert());
        assertEquals(bd(1_000_000), up.newReference());
        var back = AlertRules.evaluate(RuleMode.ANY_DROP, null, up.newReference(), bd(1_100_000), bd(1_000_000), true, false);
        assertFalse(back.alert());
    }

    @Test
    void followIncreasesOption() {
        var up = AlertRules.evaluate(RuleMode.ANY_DROP, null, bd(1_000_000), bd(1_000_000), bd(1_100_000), true, true);
        assertEquals(bd(1_100_000), up.newReference());
    }

    @Test
    void targetFiresOnceAndRearmsAboveTarget() {
        BigDecimal target = bd(900_000);
        var a = AlertRules.evaluate(RuleMode.TARGET, target, bd(1_000_000), bd(1_000_000), bd(890_000), true, false);
        assertTrue(a.alert());
        assertFalse(a.newTargetArmed());
        var b = AlertRules.evaluate(RuleMode.TARGET, target, a.newReference(), bd(890_000), bd(880_000), a.newTargetArmed(), false);
        assertFalse(b.alert(), "stays quiet while below target");
        var c = AlertRules.evaluate(RuleMode.TARGET, target, b.newReference(), bd(880_000), bd(950_000), b.newTargetArmed(), false);
        assertTrue(c.newTargetArmed(), "re-armed above target");
        var d = AlertRules.evaluate(RuleMode.TARGET, target, c.newReference(), bd(950_000), bd(899_000), c.newTargetArmed(), false);
        assertTrue(d.alert());
    }

    @Test
    void unchangedPriceDoesNothing() {
        var d = AlertRules.evaluate(RuleMode.ANY_DROP, null, bd(1_000_000), bd(1_000_000), bd(1_000_000), true, false);
        assertFalse(d.alert());
    }

    @Test
    void missingPriceIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> AlertRules.evaluate(RuleMode.ANY_DROP, null, bd(1), bd(1), BigDecimal.ZERO, true, false));
    }

    @Test
    void sanityRecheckTolerance() {
        assertTrue(AlertRules.sameWithinHalfPercent(bd(1_000_000), bd(1_004_000)));
        assertFalse(AlertRules.sameWithinHalfPercent(bd(1_000_000), bd(1_010_000)));
    }

    @Test
    void fakeDiscountFlagsRiseWithin14Days() {
        long day = 86_400_000L;
        long now = 100 * day;
        var pts = List.of(new FakeDiscount.Point(now - 20 * day, bd(1_000_000)),
                new FakeDiscount.Point(now - 6 * day, bd(1_150_000)));
        assertEquals(now - 6 * day, FakeDiscount.raisedSince(pts, now));
        var calm = List.of(new FakeDiscount.Point(now - 20 * day, bd(1_000_000)),
                new FakeDiscount.Point(now - 6 * day, bd(1_050_000)));
        assertNull(FakeDiscount.raisedSince(calm, now));
    }
}
