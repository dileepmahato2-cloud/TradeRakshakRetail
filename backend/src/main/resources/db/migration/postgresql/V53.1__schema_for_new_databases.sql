-- Makes a brand-new, empty database buildable.
--
-- Some tables and columns were only ever created by the application itself (SymbolSchemaGuard),
-- which runs AFTER Flyway. Later migrations use them - application_settings (V54, V55, V57, V68,
-- V79), volbreakout_shortlist (V67, V70, V73, V74) and the trading_journal order columns (V60,
-- V78) - so on a new server V54 failed with "relation application_settings does not exist" and
-- the application could never start.
--
-- The definitions are SymbolSchemaGuard's own. Every statement is IF NOT EXISTS: an existing
-- installation already has all of this, applies the file late (out-of-order) and nothing changes.

CREATE TABLE IF NOT EXISTS application_settings (
    id             BIGSERIAL PRIMARY KEY,
    category       VARCHAR(100) NOT NULL,
    setting_key    VARCHAR(200) NOT NULL UNIQUE,
    setting_name   VARCHAR(200) NOT NULL,
    setting_value  TEXT,
    data_type      VARCHAR(30) DEFAULT 'STRING',
    default_value  TEXT,
    min_value      TEXT,
    max_value      TEXT,
    description    TEXT,
    is_editable    INTEGER DEFAULT 1,
    is_active      INTEGER DEFAULT 1,
    display_order  INTEGER DEFAULT 0,
    config_version INTEGER DEFAULT 1,
    created_by     BIGINT,
    updated_by     BIGINT,
    created_at     TEXT,
    updated_at     TEXT
);
CREATE INDEX IF NOT EXISTS idx_appsetting_category ON application_settings (category);
CREATE INDEX IF NOT EXISTS idx_appsetting_active ON application_settings (is_active);

CREATE TABLE IF NOT EXISTS volbreakout_shortlist (
    id SERIAL PRIMARY KEY,
    user_id INTEGER NOT NULL,
    institution_id INTEGER NOT NULL DEFAULT 1,
    trade_date TEXT NOT NULL,
    rank INTEGER NOT NULL,
    symbol TEXT NOT NULL,
    sector TEXT,
    close_price DOUBLE PRECISION,
    base_price DOUBLE PRECISION,
    previous_close DOUBLE PRECISION,
    day_volume DOUBLE PRECISION,
    avg20_volume DOUBLE PRECISION,
    volume_ratio DOUBLE PRECISION,
    volume_sessions INTEGER,
    rsi14 DOUBLE PRECISION,
    atr14 DOUBLE PRECISION,
    atr_pct DOUBLE PRECISION,
    qualifying_count INTEGER,
    data_complete INTEGER DEFAULT 1,
    entry_price DOUBLE PRECISION,
    entry_price_source TEXT,
    exit_date TEXT,
    exit_price DOUBLE PRECISION,
    exit_price_source TEXT,
    return_pct DOUBLE PRECISION,
    finalized_at TEXT,
    created_at TEXT,
    updated_at TEXT
);

ALTER TABLE trading_journal ADD COLUMN IF NOT EXISTS signal_at TEXT;
ALTER TABLE trading_journal ADD COLUMN IF NOT EXISTS order_placed_at TEXT;
ALTER TABLE trading_journal ADD COLUMN IF NOT EXISTS executed_at TEXT;
ALTER TABLE trading_journal ADD COLUMN IF NOT EXISTS gross_pnl DOUBLE PRECISION;
ALTER TABLE trading_journal ADD COLUMN IF NOT EXISTS charges_breakdown TEXT;
ALTER TABLE trading_journal ADD COLUMN IF NOT EXISTS trade_status TEXT DEFAULT 'PLACED';
ALTER TABLE trading_journal ADD COLUMN IF NOT EXISTS filled_qty INTEGER DEFAULT 0;
ALTER TABLE trading_journal ADD COLUMN IF NOT EXISTS pending_qty INTEGER DEFAULT 0;
ALTER TABLE trading_journal ADD COLUMN IF NOT EXISTS broker_order_id TEXT;
ALTER TABLE trading_journal ADD COLUMN IF NOT EXISTS is_manual INTEGER DEFAULT 0;
ALTER TABLE trading_journal ADD COLUMN IF NOT EXISTS idempotency_key TEXT;
ALTER TABLE trading_journal ADD COLUMN IF NOT EXISTS product_type TEXT DEFAULT 'DELIVERY';
