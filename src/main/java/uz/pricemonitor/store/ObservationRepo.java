package uz.pricemonitor.store;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import uz.pricemonitor.model.Enums.ObsStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

@Repository
public class ObservationRepo {

    public record Observation(long id, long productId, long observedAt, ObsStatus status, BigDecimal amount,
                              String currency, BigDecimal nasiya3mMonthly, String availability,
                              String extractionMethod, String rawText, String errorCode) {}

    private static final RowMapper<Observation> MAPPER = (rs, i) -> new Observation(
            rs.getLong("id"), rs.getLong("product_id"), rs.getLong("observed_at"), ObsStatus.valueOf(rs.getString("status")),
            Db.money(rs, "amount"), rs.getString("currency"), Db.money(rs, "nasiya_3m_monthly"),
            rs.getString("availability"), rs.getString("extraction_method"), rs.getString("raw_text"), rs.getString("error_code"));

    private final JdbcTemplate jdbc;

    public ObservationRepo(JdbcTemplate jdbc, Migrator migrator) {
        this.jdbc = jdbc;
    }

    public long insert(long productId, long at, ObsStatus status, BigDecimal amount, String currency, BigDecimal nasiya,
                       String availability, String method, String raw, String error) {
        String r = raw == null ? null : (raw.length() > 200 ? raw.substring(0, 200) : raw);
        Long id = jdbc.queryForObject("""
                INSERT INTO observation (product_id, observed_at, status, amount, currency, nasiya_3m_monthly, availability,
                  extraction_method, raw_text, error_code) VALUES (?,?,?,?,?,?,?,?,?,?) RETURNING id""", Long.class,
                productId, at, status.name(), Db.money(amount), currency, Db.money(nasiya), availability, method, r, error);
        return id == null ? 0 : id;
    }

    public void setStatus(long id, ObsStatus status) {
        jdbc.update("UPDATE observation SET status = ? WHERE id = ?", status.name(), id);
    }

    public Optional<Observation> find(long id) {
        return jdbc.query("SELECT * FROM observation WHERE id = ?", MAPPER, id).stream().findFirst();
    }

    /** Successful observations with a price since the given time, oldest first. */
    public List<Observation> okSince(long productId, long since) {
        return jdbc.query("""
                SELECT * FROM observation WHERE product_id = ? AND status = 'OK' AND amount IS NOT NULL AND observed_at >= ?
                ORDER BY observed_at""", MAPPER, productId, since);
    }

    /** The first successful price ever recorded (the price when tracking started). */
    public Optional<Observation> firstOk(long productId) {
        return jdbc.query("""
                SELECT * FROM observation WHERE product_id = ? AND status = 'OK' AND amount IS NOT NULL
                ORDER BY observed_at LIMIT 1""", MAPPER, productId).stream().findFirst();
    }

    public Optional<Observation> lastOkBefore(long productId, long before) {
        return jdbc.query("""
                SELECT * FROM observation WHERE product_id = ? AND status = 'OK' AND amount IS NOT NULL AND observed_at < ?
                ORDER BY observed_at DESC LIMIT 1""", MAPPER, productId, before).stream().findFirst();
    }

    public List<Observation> latest(long productId, int limit) {
        return jdbc.query("SELECT * FROM observation WHERE product_id = ? ORDER BY observed_at DESC LIMIT ?",
                MAPPER, productId, limit);
    }

    public BigDecimal minOkSince(long productId, long since) {
        return extreme(productId, since, "ASC");
    }

    public BigDecimal maxOkSince(long productId, long since) {
        return extreme(productId, since, "DESC");
    }

    /** Amounts are exact decimal TEXT: order numerically but return the stored string, so no precision is lost. */
    private BigDecimal extreme(long productId, long since, String dir) {
        return jdbc.queryForList("SELECT amount FROM observation WHERE product_id = ? AND status = 'OK' AND amount IS NOT NULL"
                        + " AND observed_at >= ? ORDER BY CAST(amount AS REAL) " + dir + " LIMIT 1",
                String.class, productId, since).stream().findFirst().map(BigDecimal::new).orElse(null);
    }

    public List<Observation> lastErrors(long owner, int limit) {
        return jdbc.query("""
                SELECT o.* FROM observation o JOIN product p ON p.id = o.product_id
                WHERE p.owner_user_id = ? AND o.status IN ('FAILED','BLOCKED','SUSPECT')
                ORDER BY o.observed_at DESC LIMIT ?""", MAPPER, owner, limit);
    }

    public List<Observation> allForOwner(long owner, long since) {
        return jdbc.query("""
                SELECT o.* FROM observation o JOIN product p ON p.id = o.product_id
                WHERE p.owner_user_id = ? AND o.observed_at >= ? ORDER BY o.product_id, o.observed_at""", MAPPER, owner, since);
    }

    /**
     * Retention: keep everything newer than fullDays; between fullDays and dailyDays keep only the last
     * observation per product per day (daily close); delete anything older than dailyDays.
     */
    public int applyRetention(long now, int fullDays, int dailyDays, String tz) {
        long fullCut = now - fullDays * 86_400_000L;
        long dailyCut = now - dailyDays * 86_400_000L;
        // SQLite has no time zones: shift by the zone's UTC offset (Asia/Tashkent is a fixed +05:00) to get local days.
        long offsetMs = ZoneId.of(tz).getRules().getOffset(Instant.ofEpochMilli(now)).getTotalSeconds() * 1000L;
        int deleted = jdbc.update("DELETE FROM observation WHERE observed_at < ?", dailyCut);
        deleted += jdbc.update("""
                DELETE FROM observation WHERE id IN (
                  SELECT id FROM (
                    SELECT id, ROW_NUMBER() OVER (
                      PARTITION BY product_id, (observed_at + ?) / 86400000 ORDER BY observed_at DESC) AS rn
                    FROM observation WHERE observed_at < ?)
                  WHERE rn > 1)
                AND NOT EXISTS (SELECT 1 FROM pending_alert a WHERE a.observation_id = observation.id AND a.status = 'PENDING')""",
                offsetMs, fullCut);
        return deleted;
    }
}
