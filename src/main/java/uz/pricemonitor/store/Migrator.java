package uz.pricemonitor.store;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Comparator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tiny numbered-SQL migrator (V1__x.sql, V2__y.sql ...) instead of Flyway.
 * Same idea as the spec's PRAGMA user_version approach, kept in a table so each script and its version commit together.
 */
@Component
public class Migrator implements InitializingBean {
    private static final Logger log = LoggerFactory.getLogger(Migrator.class);
    private static final Pattern NAME = Pattern.compile("V(\\d+)__.*\\.sql");

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public Migrator(JdbcTemplate jdbc, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.tx = tx;
    }

    @Override
    public void afterPropertiesSet() throws Exception {
        jdbc.execute("CREATE TABLE IF NOT EXISTS pm_schema_version (version INT NOT NULL, applied_at BIGINT NOT NULL)");
        Integer current = jdbc.queryForObject("SELECT COALESCE(MAX(version), 0) FROM pm_schema_version", Integer.class);
        int cur = current == null ? 0 : current;

        Resource[] scripts = new PathMatchingResourcePatternResolver().getResources("classpath:db/migration/V*__*.sql");
        Arrays.sort(scripts, Comparator.comparingInt(Migrator::versionOf));
        for (Resource r : scripts) {
            int v = versionOf(r);
            if (v <= cur) continue;
            String sql = new String(r.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            tx.executeWithoutResult(s -> {
                // The SQLite driver runs one statement per execute(): split on ';' at line end, comments stripped.
                for (String stmt : sql.replaceAll("(?m)--.*$", "").split(";\\s*(\\r?\\n|$)")) {
                    if (!stmt.isBlank()) jdbc.execute(stmt.trim());
                }
                jdbc.update("INSERT INTO pm_schema_version(version, applied_at) VALUES (?, ?)", v, System.currentTimeMillis());
            });
            log.info("Applied migration {}", r.getFilename());
        }
    }

    private static int versionOf(Resource r) {
        Matcher m = NAME.matcher(r.getFilename() == null ? "" : r.getFilename());
        return m.matches() ? Integer.parseInt(m.group(1)) : Integer.MAX_VALUE;
    }
}
