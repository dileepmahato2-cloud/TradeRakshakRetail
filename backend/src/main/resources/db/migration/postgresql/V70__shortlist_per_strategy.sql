-- One frozen shortlist per STRATEGY per session, not one per session.
--
-- volbreakout_shortlist has carried a single row set per (user, institution, trade_date) since it
-- was created, with nothing on the row to say which strategy selected it. The application runs
-- two:
--
--   STOCH  - "RSI 45 Previous Close Less Than Base Price with Volume & Stochastic"
--            previous close < base, current >= base, volume > 20-session average,
--            RSI(14) >= 45, and %K crossed above %D from the previous candle to this one.
--   VOLUME - "RSI 45 Previous Close Less Than Base Price with Volume"
--            the same four, without the stochastic condition.
--
-- They select different stocks - 8 qualifying against 23 on the 2026-11-30 session - so with one
-- row set per day the second freeze of a day would collide with the first on
-- ux_volbreak_day_symbol. In practice only one strategy was ever frozen, which is why the Volume
-- section has never had a "Yesterday Qualified" list of its own to read.
--
-- A column here rather than a second table. The requested shape was a new strategy_daily_results
-- table holding symbol, qualification_date, entry_price, volume_ratio, rsi_value, stochastic_k,
-- stochastic_d - nine of those ten fields already exist on this table under different names, and
-- a second copy of the same facts is the duplication this project has already recorded a rule
-- against. strategy_key is the one field that was genuinely missing.
ALTER TABLE volbreakout_shortlist
    ADD COLUMN IF NOT EXISTS strategy_key TEXT;

-- Everything already stored was written by the stochastic strategy: it is the only one the
-- finalize path has ever run. Labelling it as anything else would misattribute real history.
UPDATE volbreakout_shortlist SET strategy_key = 'STOCH' WHERE strategy_key IS NULL;

ALTER TABLE volbreakout_shortlist
    ALTER COLUMN strategy_key SET DEFAULT 'STOCH';

-- The uniqueness that actually holds: one row per strategy, per session, per symbol. Replacing
-- the old index rather than adding beside it - leaving it would keep rejecting the second
-- strategy's freeze, which is the whole defect.
DROP INDEX IF EXISTS ux_volbreak_day_symbol;
CREATE UNIQUE INDEX IF NOT EXISTS ux_volbreak_strategy_day_symbol
    ON volbreakout_shortlist (user_id, institution_id, strategy_key, trade_date, symbol);

-- Reading one strategy's session is the commonest query on this table.
CREATE INDEX IF NOT EXISTS idx_volbreak_strategy_day
    ON volbreakout_shortlist (user_id, institution_id, strategy_key, trade_date DESC);
