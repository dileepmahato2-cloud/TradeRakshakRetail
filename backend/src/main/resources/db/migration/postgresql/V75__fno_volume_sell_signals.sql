-- F&O Volume Sell Signals: the list as it stood at the 15:15 lock, and nothing else.
--
-- Signal (daily, each NSE F&O stock): cumulative volume at 15:15 > average of the previous 20
-- full sessions' volume, > the previous session's full volume, and the 15:15 price < the
-- previous session's close. Only the stocks that pass at 15:15 are stored; before 15:15 the
-- screen shows a live list that is never written.
--
-- One row per lock in fno_volume_sell_runs, so "locked, no stock qualified" is recorded and
-- cannot be confused with "never locked" (the app was not running 15:15-15:30).

CREATE TABLE IF NOT EXISTS fno_volume_sell_runs (
    signal_date        DATE PRIMARY KEY,
    locked_at          TIMESTAMP NOT NULL,          -- IST wall clock of the lock
    late               BOOLEAN NOT NULL DEFAULT FALSE,
    universe_count     INTEGER,                     -- F&O stocks in the contract list
    evaluated_count    INTEGER,                     -- with 20 past sessions and a live quote
    signal_count       INTEGER,
    market_data_broker TEXT,                        -- broker that served the option chains
    note               TEXT
);

CREATE TABLE IF NOT EXISTS fno_volume_sell_signals (
    id                 BIGSERIAL PRIMARY KEY,
    signal_date        DATE NOT NULL REFERENCES fno_volume_sell_runs(signal_date) ON DELETE CASCADE,
    symbol             TEXT NOT NULL,
    sector             TEXT,
    price_1515         DOUBLE PRECISION NOT NULL,   -- LTP at the lock
    prev_close         DOUBLE PRECISION NOT NULL,
    change_pct         DOUBLE PRECISION NOT NULL,
    volume_1515        DOUBLE PRECISION NOT NULL,   -- cumulative day volume at the lock
    prev_volume        DOUBLE PRECISION NOT NULL,
    avg_volume_20      DOUBLE PRECISION NOT NULL,
    relative_volume    DOUBLE PRECISION NOT NULL,
    quote_time         TEXT,                        -- when the broker stamped the quote
    expiry_date        DATE,
    trading_days_left  INTEGER,
    strike             DOUBLE PRECISION,            -- first listed put strike below the price
    option_type        TEXT,
    premium            DOUBLE PRECISION,            -- null when the chain could not be read
    lot_size           INTEGER,
    open_interest      DOUBLE PRECISION,
    option_security_id TEXT,
    option_fetched_at  TEXT,
    option_status      TEXT NOT NULL,               -- OK, or why the option fields are empty
    UNIQUE (signal_date, symbol)
);

CREATE INDEX IF NOT EXISTS idx_fno_vol_sell_date ON fno_volume_sell_signals(signal_date);
