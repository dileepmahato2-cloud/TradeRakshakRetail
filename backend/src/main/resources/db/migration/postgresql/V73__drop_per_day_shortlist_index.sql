-- The per-day unique index on volbreakout_shortlist, dropped again - for good this time.
--
-- V70 replaced ux_volbreak_day_symbol (user, institution, trade_date, symbol) with
-- ux_volbreak_strategy_day_symbol, which adds strategy_key, so the two RSI 45 strategies can each
-- store their own 15:15 list. But SymbolSchemaGuard re-created the old index on every start-up,
-- so it came straight back. On 2026-12-08 both strategies picked PACEDIGITK; the second insert
-- hit the old index, the transaction aborted, and neither strategy's freeze for that session was
-- stored. The guard no longer creates it (same change as this migration).
--
-- Dropping an index removes no data. The per-strategy index that replaces it already exists
-- (V70); IF NOT EXISTS keeps this safe on a database where it somehow does not.
DROP INDEX IF EXISTS ux_volbreak_day_symbol;

CREATE UNIQUE INDEX IF NOT EXISTS ux_volbreak_strategy_day_symbol
    ON volbreakout_shortlist (user_id, institution_id, strategy_key, trade_date, symbol);
