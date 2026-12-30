package uz.pricemonitor.tracking;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import uz.pricemonitor.compare.GroupService;
import uz.pricemonitor.config.AppProperties;
import uz.pricemonitor.extract.Candidate;
import uz.pricemonitor.extract.Extraction;
import uz.pricemonitor.model.Enums.AlertType;
import uz.pricemonitor.model.Enums.Availability;
import uz.pricemonitor.model.Enums.CandidateKind;
import uz.pricemonitor.model.Enums.RuleMode;
import uz.pricemonitor.model.Product;
import uz.pricemonitor.store.AlertRepo;
import uz.pricemonitor.store.Db;
import uz.pricemonitor.store.Migrator;
import uz.pricemonitor.store.MiscRepo;
import uz.pricemonitor.store.ObservationRepo;
import uz.pricemonitor.store.ProductRepo;
import uz.pricemonitor.telegram.Msg;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 0% nasiya (3 × monthly = cash price) is detected on every check and told once each time it starts. */
class NasiyaDealTest {
    private static final long OWNER = 7;

    @TempDir Path dir;
    SingleConnectionDataSource ds;
    ProductRepo products;
    AlertRepo alerts;
    CheckService checks;
    long now = 1_800_000_000_000L;

    @BeforeEach
    void setUp() throws Exception {
        ds = new SingleConnectionDataSource(Db.url(dir.resolve("t.db")), true);
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        Migrator m = new Migrator(jdbc, tx);
        m.afterPropertiesSet();
        products = new ProductRepo(jdbc, m);
        alerts = new AlertRepo(jdbc, m);
        MiscRepo misc = new MiscRepo(jdbc, m);
        AppProperties props = new AppProperties();
        checks = new CheckService(null, null, null, products, new ObservationRepo(jdbc, m), alerts, misc, new IntervalPolicy(props),
                tx, props, null, new Msg(), new GroupService(products, misc, alerts));
    }

    @AfterEach
    void tearDown() { ds.destroy(); }

    private Product track(long price) {
        Product p = new Product();
        p.ownerUserId = OWNER;
        p.originalUrl = p.normalizedUrl = "https://uzum.uz/uz/product/x-1";
        p.domain = "uzum.uz";
        p.title = "Telefon";
        p.ruleMode = RuleMode.ANY_DROP;
        p.referencePrice = p.lastPrice = BigDecimal.valueOf(price);
        p.availability = Availability.IN_STOCK;
        p.offerKey = cash(1).offerKey();
        p.confidence = BigDecimal.ONE;
        p.nextCheckAt = 1;
        products.insert(p);
        return p;
    }

    private static Candidate cash(long amount) {
        return new Candidate(1, amount + " so'm", BigDecimal.valueOf(amount), "UZS", CandidateKind.CASH, "jsonld", 0.95, null);
    }

    private void check(Product p, long price, Long monthly, Availability av) {
        now += 300_000;
        Extraction ex = new Extraction();
        ex.availability = av;
        ex.add(cash(price));
        ex.nasiya3mMonthly = monthly == null ? null : BigDecimal.valueOf(monthly);
        checks.process(products.find(p.id, OWNER).orElseThrow(), ex, now);
    }

    private long deals() {
        return alerts.pending(OWNER).stream().filter(a -> a.type() == AlertType.NASIYA_DEAL).count();
    }

    @Test
    void rule() {
        assertEquals(Boolean.TRUE, NasiyaDeal.isDeal(bd(3_999_000), bd(1_333_000), null), "exactly cash");
        assertEquals(Boolean.TRUE, NasiyaDeal.isDeal(bd(1_000_000), bd(334_000), null), "rounded up by 2,000 (0.2%)");
        assertEquals(Boolean.FALSE, NasiyaDeal.isDeal(bd(1_000_000), bd(390_000), null), "17% markup is not a deal");
        assertNull(NasiyaDeal.isDeal(bd(1_000_000), null, null), "no nasiya shown: unknown");
        assertNull(NasiyaDeal.isDeal(bd(1_000_000), bd(100_000), null), "far below cash: not a 3-month figure");
        assertEquals(Boolean.TRUE, NasiyaDeal.isDeal(bd(900_000), bd(1), bd(900_000)), "the shop's own total wins");
        assertEquals(Boolean.TRUE, NasiyaDeal.isDeal(bd(450_000), bd(155_000), null), "450k vs 3 × 155k = +3.3%: good deal");
        assertEquals(0, NasiyaDeal.markupPercent(bd(450_000), bd(465_000)).compareTo(new BigDecimal("3.3")));
        assertFalse(NasiyaDeal.isZero(new BigDecimal("3.3")));
        assertEquals(Boolean.FALSE, NasiyaDeal.isDeal(bd(1_000_000), bd(354_000), null), "+6.2%: over the 5% limit");
        assertEquals(Boolean.FALSE, NasiyaDeal.isDeal(bd(1_000_000), bd(373_333), null), "Uzum's usual +12%");
        assertEquals(Boolean.TRUE, NasiyaDeal.isDeal(bd(1_000_000), bd(354_000), null, 7.0), "limit is configurable");
    }

    @Test
    void toldAgainWhenTheDealChanges() {
        Product p = track(450_000);
        check(p, 450_000, 155_000L, Availability.IN_STOCK);     // +3.3%: good deal
        check(p, 450_000, 155_000L, Availability.IN_STOCK);     // same: quiet
        assertEquals(1, deals());
        check(p, 450_000, 152_000L, Availability.IN_STOCK);     // monthly changed (+1.3%): told again
        assertEquals(2, deals());
        AlertRepo.Alert last = alerts.pending(OWNER).stream().filter(x -> x.type() == AlertType.NASIYA_DEAL)
                .reduce((a, b) -> b).orElseThrow();
        assertNotNull(last.fakeDiscountSince(), "marked as a change of an earlier deal");
        check(p, 440_000, 152_000L, Availability.IN_STOCK);     // cash changed (+3.6%): told again
        assertEquals(3, deals());
        check(p, 440_000, 152_000L, Availability.IN_STOCK);
        assertEquals(3, deals());
    }

    @Test
    void toldOncePerDealAndAgainAfterItEnds() {
        Product p = track(1_200_000);
        check(p, 1_200_000, 460_000L, Availability.IN_STOCK);   // 1,380,000 total: markup
        assertEquals(0, deals());

        check(p, 1_200_000, 400_000L, Availability.IN_STOCK);   // 1,200,000: deal starts
        assertEquals(1, deals());
        AlertRepo.Alert a = alerts.pending(OWNER).stream().filter(x -> x.type() == AlertType.NASIYA_DEAL).findFirst().orElseThrow();
        assertEquals(0, a.newAmount().compareTo(bd(1_200_000)));
        assertEquals(0, a.oldAmount().compareTo(bd(1_200_000)));

        check(p, 1_200_000, 400_000L, Availability.IN_STOCK);   // still a deal: not repeated
        check(p, 1_200_000, null, Availability.IN_STOCK);       // nasiya not shown: unknown, no change
        check(p, 1_200_000, 400_000L, Availability.IN_STOCK);
        assertEquals(1, deals());

        check(p, 1_200_000, 460_000L, Availability.IN_STOCK);   // deal ended
        check(p, 1_100_000, 366_700L, Availability.IN_STOCK);   // new deal at a lower price
        assertEquals(2, deals());
        assertTrue(alerts.pending(OWNER).stream().anyMatch(x -> x.type() == AlertType.PRICE_DROP), "the drop is told too");
    }

    @Test
    void soldOutIsNotADeal() {
        Product p = track(500_000);
        check(p, 500_000, 166_700L, Availability.OUT_OF_STOCK);
        assertEquals(0, deals());
        check(p, 500_000, 166_700L, Availability.IN_STOCK);
        assertEquals(1, deals());
    }

    private static BigDecimal bd(long v) { return BigDecimal.valueOf(v); }
}
