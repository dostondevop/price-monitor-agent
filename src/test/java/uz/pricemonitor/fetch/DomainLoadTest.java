package uz.pricemonitor.fetch;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import uz.pricemonitor.config.AppProperties;
import uz.pricemonitor.store.Db;
import uz.pricemonitor.store.Migrator;
import uz.pricemonitor.store.MiscRepo;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** A shop with many products gets requests often enough that every product is checked within the interval. */
class DomainLoadTest {
    @TempDir Path dir;

    @Test
    void gapShrinksWithProductCountButNeverBelowFloor() throws Exception {
        SingleConnectionDataSource ds = new SingleConnectionDataSource(Db.url(dir.resolve("t.db")), true);
        try {
            JdbcTemplate jdbc = new JdbcTemplate(ds);
            Migrator m = new Migrator(jdbc, new TransactionTemplate(new DataSourceTransactionManager(ds)));
            m.afterPropertiesSet();
            DomainLimiter lim = new DomainLimiter(new MiscRepo(jdbc, m), new AppProperties());
            long fiveMin = 300_000;
            lim.setLoad(Map.of("uzum.uz", 24, "store.steampowered.com", 5, "asaxiy.uz", 500), fiveMin);

            long uzum = lim.gapFor("uzum.uz");
            assertEquals(10_000, uzum, "24 products in 80% of 5 min → one every 10 s");
            assertTrue(24 * uzum <= fiveMin, "all 24 fit in 5 minutes");
            assertEquals(20_000, lim.gapFor("store.steampowered.com"), "few products: the polite default stays");
            assertEquals(DomainLimiter.FLOOR_MS, lim.gapFor("asaxiy.uz"), "never hammer a shop");
            assertEquals(20_000, lim.gapFor("unknown.uz"));
        } finally {
            ds.destroy();
        }
    }
}
