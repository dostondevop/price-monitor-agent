package uz.pricemonitor.store;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import uz.pricemonitor.model.Enums.AlertType;
import uz.pricemonitor.model.Enums.ObsStatus;
import uz.pricemonitor.model.Enums.RuleMode;
import uz.pricemonitor.model.Product;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Runs the real schema and repositories against a throw-away SQLite file. */
class SqliteStoreTest {
    private static final long DAY = 86_400_000L;
    private static final long OWNER = 42;

    @TempDir Path dir;
    SingleConnectionDataSource ds;
    JdbcTemplate jdbc;
    ProductRepo products;
    ObservationRepo observations;
    AlertRepo alerts;
    MiscRepo misc;

    @BeforeEach
    void setUp() throws Exception {
        ds = new SingleConnectionDataSource(Db.url(dir.resolve("t.db")), true);
        jdbc = new JdbcTemplate(ds);
        Migrator m = new Migrator(jdbc, new TransactionTemplate(new DataSourceTransactionManager(ds)));
        m.afterPropertiesSet();
        m.afterPropertiesSet(); // idempotent
        products = new ProductRepo(jdbc, m);
        observations = new ObservationRepo(jdbc, m);
        alerts = new AlertRepo(jdbc, m);
        misc = new MiscRepo(jdbc, m);
    }

    @AfterEach
    void tearDown() {
        ds.destroy(); // Windows keeps the file locked while the connection is open
    }

    private Product product(String url) {
        Product p = new Product();
        p.ownerUserId = OWNER;
        p.originalUrl = url;
        p.normalizedUrl = url;
        p.domain = "uzum.uz";
        p.title = "Galaxy A55 8/256";
        p.ruleMode = RuleMode.PERCENT;
        p.ruleValue = new BigDecimal("7.5");
        p.referencePrice = new BigDecimal("3999000.00");
        p.lastPrice = new BigDecimal("4E+6"); // negative scale must still round-trip exactly
        p.confidence = new BigDecimal("0.950");
        p.nextCheckAt = 1;
        return p;
    }

    @Test
    void productRoundTripKeepsExactMoneyAndNulls() {
        long id = products.insert(product("https://uzum.uz/ru/product/1"));
        assertTrue(id > 0);
        Product p = products.find(id, OWNER).orElseThrow();
        assertEquals(new BigDecimal("3999000.00"), p.referencePrice);
        assertEquals(0, p.lastPrice.compareTo(new BigDecimal("4000000")));
        assertEquals(new BigDecimal("7.5"), p.ruleValue);
        assertEquals(RuleMode.PERCENT, p.ruleMode);
        assertNull(p.groupId);
        assertNull(p.lastCheckedAt);
        assertNull(p.checkIntervalMin);
        assertTrue(p.enabled);
        assertTrue(p.targetArmed);
        assertEquals("text", jdbc.queryForObject("SELECT typeof(reference_price) FROM product", String.class));

        p.enabled = false;
        p.lastCheckedAt = 123L;
        products.update(p);
        Product q = products.find(id).orElseThrow();
        assertFalse(q.enabled);
        assertEquals(123L, q.lastCheckedAt);
        assertArrayEquals(new int[]{0, 1, 0}, products.stats(OWNER));
        assertTrue(products.due(Long.MAX_VALUE, 10).isEmpty());
    }

    @Test
    void duplicateUrlIsRejected() {
        products.insert(product("https://x/1"));
        assertThrows(Exception.class, () -> products.insert(product("https://x/1")));
    }

    @Test
    void pagingUsesLimitThenOffset() {
        for (int i = 0; i < 5; i++) products.insert(product("https://x/" + i));
        List<Product> page = products.listByOwner(OWNER, 1, 2);
        assertEquals(2, page.size());
        assertEquals(4, page.get(0).id); // id DESC: 5,4,3... skip 1
        assertEquals(5, products.countByOwner(OWNER));
    }

    @Test
    void minAndMaxAreNumericNotLexicographic() {
        long id = products.insert(product("https://x/1"));
        observations.insert(id, 10, ObsStatus.OK, new BigDecimal("999000.00"), "UZS", null, "IN_STOCK", "jsonld", null, null);
        observations.insert(id, 20, ObsStatus.OK, new BigDecimal("1000000.00"), "UZS", null, "IN_STOCK", "jsonld", null, null);
        observations.insert(id, 30, ObsStatus.OK, new BigDecimal("12000000"), "UZS", null, "IN_STOCK", "jsonld", null, null);
        observations.insert(id, 40, ObsStatus.FAILED, null, null, null, null, null, null, "TIMEOUT");
        assertEquals(new BigDecimal("999000.00"), observations.minOkSince(id, 0));
        assertEquals(new BigDecimal("12000000"), observations.maxOkSince(id, 0));
        assertNull(observations.minOkSince(id, 1000));
        assertEquals(3, observations.okSince(id, 0).size());
        assertEquals(new BigDecimal("1000000.00"), observations.lastOkBefore(id, 30).orElseThrow().amount());
    }

    @Test
    void alertsDedupAndMarkSent() {
        long id = products.insert(product("https://x/1"));
        long obs = observations.insert(id, 10, ObsStatus.OK, new BigDecimal("1"), "UZS", null, null, null, null, null);
        assertTrue(alerts.insert(OWNER, id, obs, AlertType.PRICE_DROP, new BigDecimal("2"), new BigDecimal("1"), null, null, "k1"));
        assertFalse(alerts.insert(OWNER, id, obs, AlertType.PRICE_DROP, new BigDecimal("2"), new BigDecimal("1"), null, null, "k1"));
        List<AlertRepo.Alert> pending = alerts.pending(OWNER);
        assertEquals(1, pending.size());
        assertEquals(obs, pending.get(0).observationId());
        assertNull(pending.get(0).sentAt());
        assertEquals(List.of(OWNER), alerts.ownersWithPending());
        alerts.markSent(List.of(pending.get(0).id()), 99);
        assertEquals(0, alerts.countPending(OWNER));
        assertEquals(99L, alerts.byIds(List.of(pending.get(0).id())).get(0).sentAt());
    }

    @Test
    void miscUpsertsDigestsAndGroups() {
        misc.putSetting("a", "1");
        misc.putSetting("a", "2");
        assertEquals("2", misc.setting("a").orElseThrow());
        misc.saveConversation(OWNER, "S1", "{}", 1000, 1000);
        misc.saveConversation(OWNER, "S2", "{}", 1000, 1000);
        assertEquals("S2", misc.conversation(OWNER, 1500).orElseThrow().state());
        assertEquals(1, misc.purgeExpiredConversations(5000));
        misc.saveDomain("uzum.uz", 5, 6, 1);
        misc.saveDomain("uzum.uz", 7, 8, 2);
        assertEquals(2, misc.domain("uzum.uz").orElseThrow().failures());

        long d = misc.insertDigest(OWNER, null, 5, "[1,2]", null);
        assertTrue(d > 0);
        assertNull(misc.digest(d).orElseThrow().telegramMessageId());
        misc.setDigestMessage(d, 777, "c.png");
        assertEquals(777L, misc.digest(d).orElseThrow().telegramMessageId());

        long g = misc.createGroup(OWNER, "A55");
        long p1 = products.insert(product("https://x/1"));
        products.setGroup(p1, g);
        misc.deleteEmptyGroups();
        assertEquals("A55", misc.groupName(g, OWNER).orElseThrow());
        products.delete(p1, OWNER);
        misc.deleteEmptyGroups();
        assertTrue(misc.groupName(g, OWNER).isEmpty());
    }

    @Test
    void deletingProductCascadesToObservations() {
        long id = products.insert(product("https://x/1"));
        observations.insert(id, 10, ObsStatus.OK, BigDecimal.ONE, "UZS", null, null, null, null, null);
        products.delete(id, OWNER);
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM observation", Integer.class));
    }

    @Test
    void retentionKeepsDailyCloseAndPendingAlertObservations() {
        long id = products.insert(product("https://x/1"));
        long now = 1000 * DAY;
        long oldDay = now - 200 * DAY; // inside daily window, outside full window
        long a = observations.insert(id, oldDay + 1000, ObsStatus.OK, BigDecimal.ONE, "UZS", null, null, null, null, null);
        long b = observations.insert(id, oldDay + 2000, ObsStatus.OK, new BigDecimal("2"), "UZS", null, null, null, null, null);
        long c = observations.insert(id, oldDay + 3000, ObsStatus.OK, BigDecimal.TEN, "UZS", null, null, null, null, null);
        alerts.insert(OWNER, id, a, AlertType.PRICE_DROP, null, BigDecimal.ONE, null, null, "keep");
        observations.insert(id, now - 800 * DAY, ObsStatus.OK, BigDecimal.ONE, "UZS", null, null, null, null, null);
        observations.insert(id, now - DAY, ObsStatus.OK, BigDecimal.ONE, "UZS", null, null, null, null, null);

        int removed = observations.applyRetention(now, 90, 730, "Asia/Tashkent");
        assertEquals(2, removed); // the >730-day row and the middle same-day row b
        assertTrue(observations.find(a).isPresent());   // referenced by a pending alert
        assertTrue(observations.find(b).isEmpty());
        assertTrue(observations.find(c).isPresent());   // daily close
    }

    @Test
    void vacuumIntoBackupProducesReadableCopy() throws Exception {
        products.insert(product("https://x/1"));
        Path out = dir.resolve("backup.db");
        jdbc.execute("VACUUM INTO '" + out.toAbsolutePath().toString().replace("'", "''") + "'");
        assertTrue(Files.size(out) > 0);
        SingleConnectionDataSource copy = new SingleConnectionDataSource(Db.url(out), true);
        assertEquals(1, new JdbcTemplate(copy).queryForObject("SELECT COUNT(*) FROM product", Integer.class));
        copy.destroy();
    }
}
