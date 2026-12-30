package uz.pricemonitor.store;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/** Settings, conversation state, domain state, digests and groups: small tables, one repository. */
@Repository
public class MiscRepo {
    private final JdbcTemplate jdbc;

    public MiscRepo(JdbcTemplate jdbc, Migrator migrator) {
        this.jdbc = jdbc;
    }

    // ---------- settings ----------
    public Optional<String> setting(String key) {
        return jdbc.queryForList("SELECT value FROM settings WHERE key = ?", String.class, key).stream().findFirst();
    }

    public void putSetting(String key, String value) {
        jdbc.update("INSERT INTO settings(key, value) VALUES (?, ?) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value",
                key, value);
    }

    public void deleteSetting(String key) {
        jdbc.update("DELETE FROM settings WHERE key = ?", key);
    }

    // ---------- conversation ----------
    public record Conversation(long userId, String state, String payload, long updatedAt, long expiresAt) {}

    public Optional<Conversation> conversation(long userId, long now) {
        return jdbc.query("SELECT * FROM conversation_state WHERE user_id = ? AND expires_at > ?",
                (rs, i) -> new Conversation(rs.getLong("user_id"), rs.getString("state"), rs.getString("payload"),
                        rs.getLong("updated_at"), rs.getLong("expires_at")), userId, now).stream().findFirst();
    }

    public void saveConversation(long userId, String state, String payload, long now, long ttlMs) {
        jdbc.update("""
                INSERT INTO conversation_state(user_id, state, payload, updated_at, expires_at) VALUES (?,?,?,?,?)
                ON CONFLICT (user_id) DO UPDATE SET state = EXCLUDED.state, payload = EXCLUDED.payload,
                  updated_at = EXCLUDED.updated_at, expires_at = EXCLUDED.expires_at""",
                userId, state, payload, now, now + ttlMs);
    }

    public void clearConversation(long userId) {
        jdbc.update("DELETE FROM conversation_state WHERE user_id = ?", userId);
    }

    public int purgeExpiredConversations(long now) {
        return jdbc.update("DELETE FROM conversation_state WHERE expires_at <= ?", now);
    }

    // ---------- domain state ----------
    public record DomainState(String domain, Integer minIntervalSec, long nextAllowedAt, long backoffUntil, int failures) {}

    public Optional<DomainState> domain(String domain) {
        return jdbc.query("SELECT * FROM domain_state WHERE domain = ?",
                (rs, i) -> new DomainState(rs.getString("domain"), Db.intOrNull(rs, "min_interval_sec"),
                        rs.getLong("next_allowed_at"), rs.getLong("backoff_until"), rs.getInt("consecutive_failures")),
                domain).stream().findFirst();
    }

    public List<DomainState> domains() {
        return jdbc.query("SELECT * FROM domain_state",
                (rs, i) -> new DomainState(rs.getString("domain"), Db.intOrNull(rs, "min_interval_sec"),
                        rs.getLong("next_allowed_at"), rs.getLong("backoff_until"), rs.getInt("consecutive_failures")));
    }

    public void saveDomain(String domain, long nextAllowedAt, long backoffUntil, int failures) {
        jdbc.update("""
                INSERT INTO domain_state(domain, next_allowed_at, backoff_until, consecutive_failures) VALUES (?,?,?,?)
                ON CONFLICT (domain) DO UPDATE SET next_allowed_at = EXCLUDED.next_allowed_at,
                  backoff_until = EXCLUDED.backoff_until, consecutive_failures = EXCLUDED.consecutive_failures""",
                domain, nextAllowedAt, backoffUntil, failures);
    }

    // ---------- digest messages ----------
    public record Digest(long id, long ownerUserId, Long telegramMessageId, long sentAt, String alertIds, String cardPath) {}

    public long insertDigest(long owner, Long messageId, long sentAt, String alertIdsJson, String cardPath) {
        Long id = jdbc.queryForObject("""
                INSERT INTO digest_message(owner_user_id, telegram_message_id, sent_at, alert_ids, card_path)
                VALUES (?,?,?,?,?) RETURNING id""", Long.class, owner, messageId, sentAt, alertIdsJson, cardPath);
        return id == null ? 0 : id;
    }

    public void setDigestMessage(long id, long messageId, String cardPath) {
        jdbc.update("UPDATE digest_message SET telegram_message_id = ?, card_path = ? WHERE id = ?", messageId, cardPath, id);
    }

    public void deleteDigest(long id) {
        jdbc.update("DELETE FROM digest_message WHERE id = ?", id);
    }

    public Optional<Digest> digest(long id) {
        return jdbc.query("SELECT * FROM digest_message WHERE id = ?",
                (rs, i) -> new Digest(rs.getLong("id"), rs.getLong("owner_user_id"), Db.longOrNull(rs, "telegram_message_id"),
                        rs.getLong("sent_at"), rs.getString("alert_ids"), rs.getString("card_path")), id).stream().findFirst();
    }

    // ---------- groups ----------
    public long createGroup(long owner, String name) {
        Long id = jdbc.queryForObject("INSERT INTO product_group(owner_user_id, name, created_at) VALUES (?,?,?) RETURNING id",
                Long.class, owner, name, System.currentTimeMillis());
        return id == null ? 0 : id;
    }

    public Optional<String> groupName(long id, long owner) {
        return jdbc.queryForList("SELECT name FROM product_group WHERE id = ? AND owner_user_id = ?", String.class, id, owner)
                .stream().findFirst();
    }

    public void deleteEmptyGroups() {
        jdbc.update("DELETE FROM product_group WHERE NOT EXISTS (SELECT 1 FROM product p WHERE p.group_id = product_group.id)");
    }

    public List<long[]> groupsOf(long owner) {
        return jdbc.query("""
                SELECT g.id, COUNT(p.id) FROM product_group g LEFT JOIN product p ON p.group_id = g.id
                WHERE g.owner_user_id = ? GROUP BY g.id ORDER BY g.id""",
                (rs, i) -> new long[]{rs.getLong(1), rs.getLong(2)}, owner);
    }
}
