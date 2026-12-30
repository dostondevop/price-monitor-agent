-- Price Monitor schema (SQLite, one file: %LOCALAPPDATA%\PriceMonitor\data\pricemonitor.db).
-- Money is stored as TEXT holding an exact decimal string (BigDecimal round-trips losslessly, never float).
-- Booleans are INTEGER 0/1. Timestamps are INTEGER epoch milliseconds in UTC, displayed in Asia/Tashkent.
-- Statements are separated by semicolons at line end; the migrator splits on them, so keep them out of comments.

CREATE TABLE product_group (
    id            INTEGER PRIMARY KEY,
    owner_user_id INTEGER NOT NULL,
    name          TEXT    NOT NULL,
    created_at    INTEGER NOT NULL
);

CREATE TABLE product (
    id                 INTEGER PRIMARY KEY,
    owner_user_id      INTEGER NOT NULL,
    group_id           INTEGER REFERENCES product_group(id) ON DELETE SET NULL,
    original_url       TEXT    NOT NULL,
    normalized_url     TEXT    NOT NULL,
    domain             TEXT    NOT NULL,
    title              TEXT    NOT NULL,
    variant_label      TEXT,
    image_url          TEXT,
    offer_key          TEXT,
    currency           TEXT    NOT NULL DEFAULT 'UZS',
    rule_mode          TEXT    NOT NULL DEFAULT 'ANY_DROP',
    rule_value         TEXT,
    reference_price    TEXT,
    target_armed       INTEGER NOT NULL DEFAULT 1,
    last_price         TEXT,
    nasiya_3m_monthly  TEXT,
    nasiya_3m_total    TEXT,
    nasiya_provider    TEXT,
    alert_on_nasiya    INTEGER NOT NULL DEFAULT 0,
    availability       TEXT    NOT NULL DEFAULT 'UNKNOWN',
    extraction_method  TEXT,
    candidate_kind     TEXT,
    confidence         TEXT,
    gtin               TEXT,
    mpn                TEXT,
    enabled            INTEGER NOT NULL DEFAULT 1,
    paused_reason      TEXT,
    last_checked_at    INTEGER,
    last_success_at    INTEGER,
    next_check_at      INTEGER NOT NULL,
    check_interval_min INTEGER,
    unchanged_since    INTEGER,
    fail_count         INTEGER NOT NULL DEFAULT 0,
    created_at         INTEGER NOT NULL,
    updated_at         INTEGER NOT NULL,
    CONSTRAINT uq_product_owner_url UNIQUE (owner_user_id, normalized_url)
);
CREATE INDEX ix_product_due   ON product (enabled, next_check_at);
CREATE INDEX ix_product_group ON product (group_id);

CREATE TABLE observation (
    id                INTEGER PRIMARY KEY,
    product_id        INTEGER NOT NULL REFERENCES product(id) ON DELETE CASCADE,
    observed_at       INTEGER NOT NULL,
    status            TEXT    NOT NULL,          -- OK / FAILED / BLOCKED / UNAVAILABLE / SUSPECT
    amount            TEXT,
    currency          TEXT,
    nasiya_3m_monthly TEXT,
    availability      TEXT,
    extraction_method TEXT,
    raw_text          TEXT,                      -- trimmed to 200 chars by the app
    error_code        TEXT
);
CREATE INDEX ix_observation_product_time ON observation (product_id, observed_at DESC);

CREATE TABLE pending_alert (
    id                  INTEGER PRIMARY KEY,
    owner_user_id       INTEGER NOT NULL,
    product_id          INTEGER NOT NULL REFERENCES product(id) ON DELETE CASCADE,
    observation_id      INTEGER,
    type                TEXT    NOT NULL,         -- PRICE_DROP / BACK_IN_STOCK / NEW_CHEAPEST_SHOP / NASIYA_DROP
    old_amount          TEXT,
    new_amount          TEXT,
    low_30d             TEXT,
    fake_discount_since INTEGER,
    status              TEXT    NOT NULL DEFAULT 'PENDING',
    created_at          INTEGER NOT NULL,
    sent_at             INTEGER,
    dedup_key           TEXT    NOT NULL UNIQUE
);
CREATE INDEX ix_alert_status_time ON pending_alert (status, created_at);

CREATE TABLE digest_message (
    id                  INTEGER PRIMARY KEY,
    owner_user_id       INTEGER NOT NULL,
    telegram_message_id INTEGER,
    sent_at             INTEGER NOT NULL,
    alert_ids           TEXT    NOT NULL,          -- JSON array
    card_path           TEXT
);

CREATE TABLE conversation_state (
    user_id    INTEGER PRIMARY KEY,
    state      TEXT    NOT NULL,
    payload    TEXT,                               -- small JSON
    updated_at INTEGER NOT NULL,
    expires_at INTEGER NOT NULL
);

CREATE TABLE domain_state (
    domain               TEXT PRIMARY KEY,
    min_interval_sec     INTEGER,
    next_allowed_at      INTEGER NOT NULL DEFAULT 0,
    backoff_until        INTEGER NOT NULL DEFAULT 0,
    consecutive_failures INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE settings (
    key   TEXT PRIMARY KEY,
    value TEXT
);
