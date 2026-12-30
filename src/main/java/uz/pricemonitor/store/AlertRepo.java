package uz.pricemonitor.store;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import uz.pricemonitor.model.Enums.AlertType;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.stream.Collectors;

@Repository
public class AlertRepo {

    public record Alert(long id, long ownerUserId, long productId, Long observationId, AlertType type,
                        BigDecimal oldAmount, BigDecimal newAmount, BigDecimal low30d, Long fakeDiscountSince,
                        String status, long createdAt, Long sentAt, String dedupKey) {}

    private static final RowMapper<Alert> MAPPER = (rs, i) -> new Alert(
            rs.getLong("id"), rs.getLong("owner_user_id"), rs.getLong("product_id"), Db.longOrNull(rs, "observation_id"),
            AlertType.valueOf(rs.getString("type")), Db.money(rs, "old_amount"), Db.money(rs, "new_amount"),
            Db.money(rs, "low_30d"), Db.longOrNull(rs, "fake_discount_since"), rs.getString("status"),
            rs.getLong("created_at"), Db.longOrNull(rs, "sent_at"), rs.getString("dedup_key"));

    private final JdbcTemplate jdbc;

    public AlertRepo(JdbcTemplate jdbc, Migrator migrator) {
        this.jdbc = jdbc;
    }

    /** Inserts a PENDING alert. Returns false when the dedup key already exists (never alert twice). */
    public boolean insert(long owner, long productId, Long observationId, AlertType type, BigDecimal oldAmount,
                          BigDecimal newAmount, BigDecimal low30d, Long fakeSince, String dedupKey) {
        return jdbc.update("""
                INSERT INTO pending_alert (owner_user_id, product_id, observation_id, type, old_amount, new_amount, low_30d,
                  fake_discount_since, status, created_at, dedup_key)
                VALUES (?,?,?,?,?,?,?,?, 'PENDING', ?, ?) ON CONFLICT (dedup_key) DO NOTHING""",
                owner, productId, observationId, type.name(), Db.money(oldAmount), Db.money(newAmount), Db.money(low30d), fakeSince,
                System.currentTimeMillis(), dedupKey) == 1;
    }

    public List<Long> ownersWithPending() {
        return jdbc.queryForList("SELECT DISTINCT owner_user_id FROM pending_alert WHERE status = 'PENDING'", Long.class);
    }

    public List<Alert> pending(long owner) {
        return jdbc.query("SELECT * FROM pending_alert WHERE owner_user_id = ? AND status = 'PENDING' ORDER BY created_at",
                MAPPER, owner);
    }

    public int countPending(long owner) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pending_alert WHERE owner_user_id = ? AND status = 'PENDING'",
                Integer.class, owner);
        return n == null ? 0 : n;
    }

    public List<Alert> byIds(Collection<Long> ids) {
        if (ids.isEmpty()) return List.of();
        String in = ids.stream().map(String::valueOf).collect(Collectors.joining(","));
        return jdbc.query("SELECT * FROM pending_alert WHERE id IN (" + in + ") ORDER BY id", MAPPER);
    }

    public void markSent(Collection<Long> ids, long at) {
        if (ids.isEmpty()) return;
        String in = ids.stream().map(String::valueOf).collect(Collectors.joining(","));
        jdbc.update("UPDATE pending_alert SET status = 'SENT', sent_at = ? WHERE id IN (" + in + ")", at);
    }

    /** Was there already an alert of this type for the product (used for NEW_CHEAPEST_SHOP once-only). */
    public boolean existsKey(String dedupKey) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pending_alert WHERE dedup_key = ?", Integer.class, dedupKey);
        return n != null && n > 0;
    }
}
