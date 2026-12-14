-- F&O Volume Sell Signals, all five conditions: the section's existing three (volume above the
-- 20-day average, above yesterday's volume, price below yesterday's close) plus a bearish
-- Stochastic RSI (14, 28, 3, 3) cross with %K and %D both above 80 on the latest completed candle.
--
-- Nothing of V75/V79 changes: the 15:15 lock keeps storing its own list in fno_volume_sell_signals.
-- Here a stock is stored the first time all five hold on a day, once per candle width, with the
-- values it had at that moment. A row is never updated: it is the record of what was signalled.

CREATE TABLE IF NOT EXISTS fno_stoch_sell_signals (
    id               BIGSERIAL PRIMARY KEY,
    signal_date      DATE NOT NULL,
    timeframe        TEXT NOT NULL,               -- 60 (one-hour candles) or DAILY
    symbol           TEXT NOT NULL,
    company_name     TEXT,
    signal_at        TIMESTAMP NOT NULL,          -- IST wall clock: first check at which all five held
    price            DOUBLE PRECISION NOT NULL,   -- live price at signal_at
    prev_close       DOUBLE PRECISION NOT NULL,
    volume           DOUBLE PRECISION NOT NULL,   -- cumulative day volume at signal_at
    avg_volume_20    DOUBLE PRECISION NOT NULL,   -- previous 20 full sessions, today excluded
    prev_volume      DOUBLE PRECISION NOT NULL,
    volume_ratio     DOUBLE PRECISION NOT NULL,   -- volume / avg_volume_20
    stoch_k          DOUBLE PRECISION NOT NULL,   -- on the latest completed candle
    stoch_d          DOUBLE PRECISION NOT NULL,
    stoch_k_prev     DOUBLE PRECISION NOT NULL,   -- on the candle before it
    stoch_d_prev     DOUBLE PRECISION NOT NULL,
    candle_start     TIMESTAMP NOT NULL,          -- the completed candle that crossed, IST
    candle_end       TIMESTAMP NOT NULL,
    candle_source    TEXT NOT NULL,               -- broker key, or STORED
    quote_time       TEXT,
    created_at       TIMESTAMP NOT NULL DEFAULT now(),
    UNIQUE (signal_date, timeframe, symbol)
);

-- One row per day and candle width, so "checked, nothing qualified" is never confused with
-- "the application was not running".
CREATE TABLE IF NOT EXISTS fno_stoch_sell_runs (
    signal_date      DATE NOT NULL,
    timeframe        TEXT NOT NULL,
    first_check_at   TIMESTAMP NOT NULL,          -- IST
    last_check_at    TIMESTAMP NOT NULL,
    checks           INTEGER NOT NULL DEFAULT 1,
    universe_count   INTEGER,                     -- F&O stocks in the contract list
    evaluated_count  INTEGER,                     -- with a live quote and 20 past sessions, last check
    volume_price     INTEGER,                     -- meeting conditions 1-3, last check
    stoch_judged     INTEGER,                     -- of those, with enough completed candles
    note             TEXT,
    PRIMARY KEY (signal_date, timeframe)
);
