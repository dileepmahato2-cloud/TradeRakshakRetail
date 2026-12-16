-- dhan_symbol_overrides (the symbol corrections of the Dhan historical backfill) is read and written by
-- DhanHistoricalBackfillService, but no migration or startup guard ever created it; development databases
-- had it from an older build. On a clean server every symbol correction failed with "relation does not exist".
-- Same columns and key as the development table; changes nothing where it already exists.
CREATE TABLE IF NOT EXISTS dhan_symbol_overrides (
    id               BIGSERIAL PRIMARY KEY,
    user_id          BIGINT,
    original_symbol  TEXT NOT NULL,
    corrected_symbol TEXT,
    isin             TEXT,
    security_id      TEXT,
    exchange_segment TEXT,
    instrument       TEXT,
    matched_name     TEXT,
    resolved         INTEGER DEFAULT 0,
    resolve_note     TEXT,
    created_at       TEXT,
    updated_at       TEXT
);
CREATE UNIQUE INDEX IF NOT EXISTS idx_dhan_sym_override_key
    ON dhan_symbol_overrides (user_id, upper(trim(both from original_symbol)));
