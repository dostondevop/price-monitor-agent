package uz.pricemonitor.store;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import uz.pricemonitor.model.Enums.Availability;
import uz.pricemonitor.model.Enums.RuleMode;
import uz.pricemonitor.model.Product;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

@Repository
public class ProductRepo {
    private final JdbcTemplate jdbc;

    public ProductRepo(JdbcTemplate jdbc, Migrator migrator) {
        this.jdbc = jdbc;
    }

    static final RowMapper<Product> MAPPER = ProductRepo::map;

    private static Product map(ResultSet rs, int i) throws SQLException {
        Product p = new Product();
        p.id = rs.getLong("id");
        p.ownerUserId = rs.getLong("owner_user_id");
        p.groupId = Db.longOrNull(rs, "group_id");
        p.originalUrl = rs.getString("original_url");
        p.normalizedUrl = rs.getString("normalized_url");
        p.domain = rs.getString("domain");
        p.title = rs.getString("title");
        p.variantLabel = rs.getString("variant_label");
        p.imageUrl = rs.getString("image_url");
        p.offerKey = rs.getString("offer_key");
        p.currency = rs.getString("currency");
        p.ruleMode = RuleMode.valueOf(rs.getString("rule_mode"));
        p.ruleValue = Db.money(rs, "rule_value");
        p.referencePrice = Db.money(rs, "reference_price");
        p.targetArmed = rs.getBoolean("target_armed");
        p.lastPrice = Db.money(rs, "last_price");
        p.nasiya3mMonthly = Db.money(rs, "nasiya_3m_monthly");
        p.nasiya3mTotal = Db.money(rs, "nasiya_3m_total");
        p.nasiyaProvider = rs.getString("nasiya_provider");
        p.alertOnNasiya = rs.getBoolean("alert_on_nasiya");
        p.availability = Availability.valueOf(rs.getString("availability"));
        p.extractionMethod = rs.getString("extraction_method");
        p.candidateKind = rs.getString("candidate_kind");
        p.confidence = Db.money(rs, "confidence");
        p.gtin = rs.getString("gtin");
        p.mpn = rs.getString("mpn");
        p.enabled = rs.getBoolean("enabled");
        p.pausedReason = rs.getString("paused_reason");
        p.lastCheckedAt = Db.longOrNull(rs, "last_checked_at");
        p.lastSuccessAt = Db.longOrNull(rs, "last_success_at");
        p.nextCheckAt = rs.getLong("next_check_at");
        p.checkIntervalMin = Db.intOrNull(rs, "check_interval_min");
        p.unchangedSince = Db.longOrNull(rs, "unchanged_since");
        p.failCount = rs.getInt("fail_count");
        p.createdAt = rs.getLong("created_at");
        p.updatedAt = rs.getLong("updated_at");
        return p;
    }

    public Optional<Product> find(long id) {
        return jdbc.query("SELECT * FROM product WHERE id = ?", MAPPER, id).stream().findFirst();
    }

    public Optional<Product> find(long id, long owner) {
        return jdbc.query("SELECT * FROM product WHERE id = ? AND owner_user_id = ?", MAPPER, id, owner).stream().findFirst();
    }

    public Optional<Product> findByUrl(long owner, String normalizedUrl) {
        return jdbc.query("SELECT * FROM product WHERE owner_user_id = ? AND normalized_url = ?", MAPPER, owner, normalizedUrl)
                .stream().findFirst();
    }

    public List<Product> listByOwner(long owner, int offset, int limit) {
        return jdbc.query("SELECT * FROM product WHERE owner_user_id = ? ORDER BY id DESC LIMIT ? OFFSET ?",
                MAPPER, owner, limit, offset);
    }

    public List<Product> allByOwner(long owner) {
        return jdbc.query("SELECT * FROM product WHERE owner_user_id = ? ORDER BY id", MAPPER, owner);
    }

    public List<Product> byGroup(long groupId) {
        return jdbc.query("SELECT * FROM product WHERE group_id = ? ORDER BY id", MAPPER, groupId);
    }

    public int countByOwner(long owner) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM product WHERE owner_user_id = ?", Integer.class, owner);
        return n == null ? 0 : n;
    }

    public List<Product> due(long now, int limit) {
        return jdbc.query("SELECT * FROM product WHERE enabled = 1 AND next_check_at <= ? ORDER BY next_check_at LIMIT ?",
                MAPPER, now, limit);
    }

    /** Safety net: active products not looked at since {@code cutoff} are made due now. Returns their ids. */
    public List<Long> rescueStale(long cutoff, long now) {
        List<Long> ids = jdbc.queryForList("""
                SELECT id FROM product WHERE enabled = 1 AND COALESCE(last_checked_at, created_at) < ? AND next_check_at > ?""",
                Long.class, cutoff, now);
        // due "since its last check": the longest-waiting product goes first in the oldest-first queue
        for (Long id : ids) {
            jdbc.update("UPDATE product SET next_check_at = COALESCE(last_checked_at, created_at) WHERE id = ?", id);
        }
        return ids;
    }

    /** Pulls checks scheduled further out than {@code latest} (old slower schedules) back in. Returns how many. */
    public int clampNextCheck(long latest) {
        return jdbc.update("UPDATE product SET next_check_at = ? - (ABS(RANDOM()) % 120000) WHERE enabled = 1 AND fail_count = 0 AND next_check_at > ?",
                latest, latest);
    }

    /** Active products per shop domain (all owners), for spacing requests so every product fits in its interval. */
    public java.util.Map<String, Integer> activeCountByDomain() {
        java.util.Map<String, Integer> m = new java.util.HashMap<>();
        jdbc.query("SELECT domain, COUNT(*) FROM product WHERE enabled = 1 GROUP BY domain",
                rs -> { m.put(rs.getString(1), rs.getInt(2)); });
        return m;
    }

    public List<Product> overdue(long now) {
        return jdbc.query("SELECT * FROM product WHERE enabled = 1 AND next_check_at <= ?", MAPPER, now);
    }

    public List<Product> failingSince(long owner, long before) {
        return jdbc.query("""
                SELECT * FROM product WHERE owner_user_id = ? AND enabled = 1 AND fail_count > 0
                AND COALESCE(last_success_at, created_at) < ? ORDER BY id""", MAPPER, owner, before);
    }

    public Long nextDueAt() {
        return jdbc.queryForObject("SELECT MIN(next_check_at) FROM product WHERE enabled = 1", Long.class);
    }

    public int[] stats(long owner) {
        return jdbc.queryForObject("""
                SELECT COALESCE(SUM(enabled = 1), 0), COALESCE(SUM(enabled = 0), 0), COALESCE(SUM(enabled = 1 AND fail_count > 0), 0)
                FROM product WHERE owner_user_id = ?""",
                (rs, i) -> new int[]{rs.getInt(1), rs.getInt(2), rs.getInt(3)}, owner);
    }

    public int countEnabled(long owner) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM product WHERE owner_user_id = ? AND enabled = 1", Integer.class, owner);
        return n == null ? 0 : n;
    }

    public long insert(Product p) {
        long now = System.currentTimeMillis();
        p.createdAt = now;
        p.updatedAt = now;
        Long id = jdbc.queryForObject("""
                INSERT INTO product (owner_user_id, group_id, original_url, normalized_url, domain, title, variant_label, image_url,
                  offer_key, currency, rule_mode, rule_value, reference_price, target_armed, last_price, nasiya_3m_monthly,
                  nasiya_3m_total, nasiya_provider, alert_on_nasiya, availability, extraction_method, candidate_kind, confidence,
                  gtin, mpn, enabled, next_check_at, check_interval_min, unchanged_since, fail_count, last_checked_at,
                  last_success_at, created_at, updated_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id""",
                Long.class,
                p.ownerUserId, p.groupId, p.originalUrl, p.normalizedUrl, p.domain, p.title, p.variantLabel, p.imageUrl,
                p.offerKey, p.currency, p.ruleMode.name(), Db.money(p.ruleValue), Db.money(p.referencePrice), p.targetArmed, Db.money(p.lastPrice),
                Db.money(p.nasiya3mMonthly), Db.money(p.nasiya3mTotal), p.nasiyaProvider, p.alertOnNasiya, p.availability.name(),
                p.extractionMethod, p.candidateKind, Db.money(p.confidence), p.gtin, p.mpn, p.enabled, p.nextCheckAt,
                p.checkIntervalMin, p.unchangedSince, p.failCount, p.lastCheckedAt, p.lastSuccessAt, p.createdAt, p.updatedAt);
        p.id = id == null ? 0 : id;
        return p.id;
    }

    public void update(Product p) {
        p.updatedAt = System.currentTimeMillis();
        jdbc.update("""
                UPDATE product SET group_id=?, title=?, variant_label=?, image_url=?, offer_key=?, currency=?, rule_mode=?,
                  rule_value=?, reference_price=?, target_armed=?, last_price=?, nasiya_3m_monthly=?, nasiya_3m_total=?,
                  nasiya_provider=?, alert_on_nasiya=?, availability=?, extraction_method=?, candidate_kind=?, confidence=?,
                  gtin=?, mpn=?, enabled=?, paused_reason=?, last_checked_at=?, last_success_at=?, next_check_at=?,
                  check_interval_min=?, unchanged_since=?, fail_count=?, updated_at=?
                WHERE id=?""",
                p.groupId, p.title, p.variantLabel, p.imageUrl, p.offerKey, p.currency, p.ruleMode.name(), Db.money(p.ruleValue),
                Db.money(p.referencePrice), p.targetArmed, Db.money(p.lastPrice), Db.money(p.nasiya3mMonthly), Db.money(p.nasiya3mTotal), p.nasiyaProvider,
                p.alertOnNasiya, p.availability.name(), p.extractionMethod, p.candidateKind, Db.money(p.confidence), p.gtin, p.mpn,
                p.enabled, p.pausedReason, p.lastCheckedAt, p.lastSuccessAt, p.nextCheckAt, p.checkIntervalMin,
                p.unchangedSince, p.failCount, p.updatedAt, p.id);
    }

    public void setNextCheck(long id, long at) {
        jdbc.update("UPDATE product SET next_check_at = ? WHERE id = ?", at, id);
    }

    public void setGroup(long id, Long groupId) {
        jdbc.update("UPDATE product SET group_id = ?, updated_at = ? WHERE id = ?", groupId, System.currentTimeMillis(), id);
    }

    public void delete(long id, long owner) {
        jdbc.update("DELETE FROM product WHERE id = ? AND owner_user_id = ?", id, owner);
    }

    public List<long[]> ownersWithProducts() {
        return jdbc.query("SELECT DISTINCT owner_user_id FROM product", (rs, i) -> new long[]{rs.getLong(1)});
    }
}
