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

/** Sold-out products: availability and price are both watched, and each change alerts exactly once. */
class StockTrackingTest {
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
        ObservationRepo observations = new ObservationRepo(jdbc, m);
        alerts = new AlertRepo(jdbc, m);
        MiscRepo misc = new MiscRepo(jdbc, m);
        AppProperties props = new AppProperties();
        checks = new CheckService(null, null, null, products, observations, alerts, misc, new IntervalPolicy(props), tx,
                props, null, new Msg(), new GroupService(products, misc, alerts));
    }

    @AfterEach
    void tearDown() {
        ds.destroy();
    }

    private static Candidate cash(long amount) {
        return new Candidate(1, amount + " so'm", BigDecimal.valueOf(amount), "UZS", CandidateKind.CASH, "jsonld", 0.95, null);
    }

    private static Extraction page(Availability av, Long price) {
        Extraction ex = new Extraction();
        ex.availability = av;
        if (price != null) ex.add(cash(price));
        return ex;
    }

    private Product track(BigDecimal price, Availability av) {
        Product p = new Product();
        p.ownerUserId = OWNER;
        p.originalUrl = p.normalizedUrl = "https://uzum.uz/uz/product/x-1";
        p.domain = "uzum.uz";
        p.title = "Suv idish";
        p.ruleMode = RuleMode.ANY_DROP;
        p.referencePrice = price;
        p.lastPrice = price;
        p.availability = av;
        p.offerKey = price == null ? null : cash(1).offerKey();
        p.confidence = BigDecimal.ONE;
        p.nextCheckAt = 1;
        products.insert(p);
        return p;
    }

    private void check(Product p, Availability av, Long price) {
        now += 600_000;
        checks.process(products.find(p.id, OWNER).orElseThrow(), page(av, price), now);
    }

    private List<AlertType> alertTypes() {
        return alerts.pending(OWNER).stream().map(AlertRepo.Alert::type).toList();
    }

    @Test
    void soldOutWithoutPriceAlertsWhenBackAndThenOnDrops() {
        Product p = track(null, Availability.OUT_OF_STOCK);

        check(p, Availability.OUT_OF_STOCK, null);
        assertTrue(alertTypes().isEmpty(), "still sold out: nothing to say");

        check(p, Availability.IN_STOCK, 76_440L);
        assertEquals(List.of(AlertType.BACK_IN_STOCK), alertTypes());
        Product back = products.find(p.id, OWNER).orElseThrow();
        assertEquals(Availability.IN_STOCK, back.availability);
        assertEquals(0, back.lastPrice.compareTo(BigDecimal.valueOf(76_440)), "the returning price is remembered");

        check(p, Availability.IN_STOCK, 70_000L);
        assertEquals(List.of(AlertType.BACK_IN_STOCK, AlertType.PRICE_DROP), alertTypes());
    }

    @Test
    void comingBackCheaperSendsBothAlerts() {
        Product p = track(BigDecimal.valueOf(79_000), Availability.IN_STOCK);

        check(p, Availability.OUT_OF_STOCK, 70_000L);
        assertTrue(alertTypes().isEmpty(), "a price you cannot buy at is not a drop");
        assertEquals(Availability.OUT_OF_STOCK, products.find(p.id, OWNER).orElseThrow().availability);

        check(p, Availability.IN_STOCK, 76_440L);
        List<AlertType> types = alertTypes();
        assertTrue(types.contains(AlertType.BACK_IN_STOCK), "back in stock: " + types);
        assertTrue(types.contains(AlertType.PRICE_DROP), "and cheaper than when tracked: " + types);
        AlertRepo.Alert drop = alerts.pending(OWNER).stream().filter(a -> a.type() == AlertType.PRICE_DROP).findFirst().orElseThrow();
        assertEquals(0, drop.oldAmount().compareTo(BigDecimal.valueOf(79_000)));
    }

    @Test
    void soldOutAgainAndBackAgainAlertsEachTime() {
        Product p = track(BigDecimal.valueOf(50_000), Availability.IN_STOCK);
        check(p, Availability.OUT_OF_STOCK, null);
        check(p, Availability.IN_STOCK, 50_000L);
        check(p, Availability.OUT_OF_STOCK, null);
        check(p, Availability.IN_STOCK, 50_000L);
        assertEquals(List.of(AlertType.BACK_IN_STOCK, AlertType.BACK_IN_STOCK), alertTypes());
    }
}
