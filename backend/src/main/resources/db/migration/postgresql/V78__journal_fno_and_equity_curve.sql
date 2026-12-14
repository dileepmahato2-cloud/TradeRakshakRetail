-- Manual trade record with Futures and Options, and the Trade Journal equity curve (2026-12-10).
--
-- 1. trading_journal learns what kind of instrument a row is. Every existing row is an equity
--    trade held long, so the defaults describe it exactly and nothing already stored changes
--    meaning:
--      segment          EQUITY | FUTURES | OPTIONS
--      instrument_type  EQ | FUT | CE | PE
--      position_side    LONG | SHORT   (a short trade's entry is the sell; buy_price keeps the
--                                       ENTRY price and sell_price the EXIT price for both sides)
--      lots / lot_size  quantity = lots x lot_size; an equity row is lots=quantity, lot_size=1
--      position_status  OPEN | CLOSED | EXPIRED (the position, apart from the order lifecycle
--                       in trade_status, where EXPIRED already means an unfilled order)
--      charges_source   CALCULATED (Dhan's rates) | USER (a figure typed on the form)
--    Notes are the existing user_remarks; strategy_tag is new.
--    "Manual" and "Paper" on the new screens are the existing trading_mode (REAL / PAPER); no
--    second column says the same thing.
ALTER TABLE trading_journal ADD COLUMN IF NOT EXISTS segment             TEXT;
ALTER TABLE trading_journal ADD COLUMN IF NOT EXISTS instrument_type     TEXT;
ALTER TABLE trading_journal ADD COLUMN IF NOT EXISTS position_side       TEXT;
ALTER TABLE trading_journal ADD COLUMN IF NOT EXISTS expiry_date         TEXT;
ALTER TABLE trading_journal ADD COLUMN IF NOT EXISTS strike              DOUBLE PRECISION;
ALTER TABLE trading_journal ADD COLUMN IF NOT EXISTS lot_size            INTEGER;
ALTER TABLE trading_journal ADD COLUMN IF NOT EXISTS lots                INTEGER;
ALTER TABLE trading_journal ADD COLUMN IF NOT EXISTS strategy_tag        TEXT;
ALTER TABLE trading_journal ADD COLUMN IF NOT EXISTS position_status     TEXT;
ALTER TABLE trading_journal ADD COLUMN IF NOT EXISTS charges_source      TEXT;
ALTER TABLE trading_journal ADD COLUMN IF NOT EXISTS instrument_label    TEXT;

UPDATE trading_journal SET segment = 'EQUITY'        WHERE segment IS NULL;
UPDATE trading_journal SET instrument_type = 'EQ'    WHERE instrument_type IS NULL;
UPDATE trading_journal SET position_side = 'LONG'    WHERE position_side IS NULL;
UPDATE trading_journal SET lot_size = 1              WHERE lot_size IS NULL;
UPDATE trading_journal SET lots = COALESCE(quantity, 0) WHERE lots IS NULL;
UPDATE trading_journal SET charges_source = 'CALCULATED' WHERE charges_source IS NULL;
UPDATE trading_journal SET instrument_label = symbol WHERE instrument_label IS NULL;
-- The position's state from what is already stored: an exit price or a CLOSED status is closed.
UPDATE trading_journal
   SET position_status = CASE
         WHEN COALESCE(sell_price, 0) > 0 OR UPPER(COALESCE(trade_status, '')) = 'CLOSED' THEN 'CLOSED'
         ELSE 'OPEN' END
 WHERE position_status IS NULL;

ALTER TABLE trading_journal ALTER COLUMN segment         SET DEFAULT 'EQUITY';
ALTER TABLE trading_journal ALTER COLUMN instrument_type SET DEFAULT 'EQ';
ALTER TABLE trading_journal ALTER COLUMN position_side   SET DEFAULT 'LONG';
ALTER TABLE trading_journal ALTER COLUMN lot_size        SET DEFAULT 1;
ALTER TABLE trading_journal ALTER COLUMN charges_source  SET DEFAULT 'CALCULATED';

CREATE INDEX IF NOT EXISTS idx_tj_user_segment ON trading_journal (user_id, segment);

-- 2. One row per user, trading day, account and segment: the equity curve's points.
--    realised = net P&L of every trade closed on or before the day; open_pl = open positions
--    marked at that day's close; total = realised + open_pl. open_pl and total are NULL when an
--    open position had no price that day - a gap on the chart, never a guessed figure.
--    source REBUILT = worked out from closing prices; LIVE = refreshed during the session.
CREATE TABLE IF NOT EXISTS journal_pnl_snapshot (
    user_id      BIGINT  NOT NULL,
    snap_date    TEXT    NOT NULL,
    trade_type   TEXT    NOT NULL,   -- MANUAL (real money) | PAPER
    segment      TEXT    NOT NULL,   -- EQUITY | FUTURES | OPTIONS
    realised     DOUBLE PRECISION NOT NULL DEFAULT 0,
    open_pl      DOUBLE PRECISION,
    total        DOUBLE PRECISION,
    open_trades  INTEGER NOT NULL DEFAULT 0,
    unpriced     INTEGER NOT NULL DEFAULT 0,
    source       TEXT    NOT NULL DEFAULT 'REBUILT',
    updated_at   TEXT,
    PRIMARY KEY (user_id, snap_date, trade_type, segment)
);

-- What the snapshots were built from, so a change made outside the journal screens (the paper
-- simulator, the order engine, a broker import) is noticed and the curve rebuilt.
CREATE TABLE IF NOT EXISTS journal_pnl_state (
    user_id          BIGINT PRIMARY KEY,
    fingerprint      TEXT,
    rebuilt_at       TEXT,
    live_start_date  TEXT
);

-- 3. Prices the journal marked a position at, for instruments with no other stored daily close:
--    futures and option contracts (CLOSE, from the broker's daily candles - the shared candle table
--    feeds the stock screens, so contracts are kept out of it) and the last live refresh of a day
--    (LIVE), which stands as that day's close when no official close is stored.
CREATE TABLE IF NOT EXISTS journal_mark_prices (
    instrument_key  TEXT    NOT NULL,   -- equity symbol, or FNO:<security id>
    trade_date      TEXT    NOT NULL,
    price           DOUBLE PRECISION NOT NULL,
    source          TEXT    NOT NULL,   -- CLOSE | LIVE
    updated_at      TEXT,
    PRIMARY KEY (instrument_key, trade_date)
);
