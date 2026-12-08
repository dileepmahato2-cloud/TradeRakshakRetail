-- Yesterday Qualified Stocks: the entry is the NEXT working day's 09:30 price (user's rule,
-- 2026-12-08), for the strategies listed in volbreakout.entry930.strategies (VOLUME by default).
--
-- One value per finalized stock, written once:
--   * by Entry930Service at 09:30 IST on the entry day - the broker's last traded price
--     (entry_930_source LTP_0930, entry_930_approx false);
--   * or, when that capture was missed, the OPEN of that day's 09:15 hourly candle
--     (HOURLY_0915_OPEN, entry_930_approx true). The same fallback backfills older rows.
-- No candles are stored for this.
--
-- The 15:15 cut-off price stays where it is (entry_price / entry_price_source): nothing is
-- deleted or overwritten. The exit is the entry day's close, in the existing exit_date /
-- exit_price / exit_price_source columns, which already hold "the close of the next session".
ALTER TABLE volbreakout_shortlist
    ADD COLUMN IF NOT EXISTS entry_date_930   TEXT,
    ADD COLUMN IF NOT EXISTS entry_price_930  DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS entry_930_at     TEXT,
    ADD COLUMN IF NOT EXISTS entry_930_source TEXT,
    ADD COLUMN IF NOT EXISTS entry_930_approx BOOLEAN NOT NULL DEFAULT FALSE;

COMMENT ON COLUMN volbreakout_shortlist.entry_date_930 IS
    'The working day after trade_date (weekends and NSE holidays skipped) - the day the position is entered.';
COMMENT ON COLUMN volbreakout_shortlist.entry_price_930 IS
    'Entry price at 09:30 IST on entry_date_930. NULL until captured or backfilled.';
COMMENT ON COLUMN volbreakout_shortlist.entry_930_at IS
    'IST time the price is from: the capture time for LTP_0930, the candle start for HOURLY_0915_OPEN.';
COMMENT ON COLUMN volbreakout_shortlist.entry_930_source IS
    'LTP_0930 (live price read at 09:30) or HOURLY_0915_OPEN (fallback: open of the 09:15 hourly candle).';
COMMENT ON COLUMN volbreakout_shortlist.entry_930_approx IS
    'TRUE when entry_price_930 is the 09:15 hourly open standing in for a missed 09:30 capture.';
