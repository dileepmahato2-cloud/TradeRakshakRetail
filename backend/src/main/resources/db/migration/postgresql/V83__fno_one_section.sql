-- F&O Volume Sell Signals becomes one list: the stocks meeting all five conditions (V80).
--
-- The separate three-condition list and its 15:15 lock are no longer written. Its tables
-- (fno_volume_sell_runs, fno_volume_sell_signals) and every row in them stay as they are.
-- What that list showed beside a signal - the put strike, premium, OI buildup, score, trade plan
-- and outcome - now belongs to the five-condition signals, so they get the same columns.

ALTER TABLE fno_stoch_sell_signals
    ADD COLUMN IF NOT EXISTS sector               TEXT,
    ADD COLUMN IF NOT EXISTS expiry_date          DATE,
    ADD COLUMN IF NOT EXISTS trading_days_left    INTEGER,
    ADD COLUMN IF NOT EXISTS strike               DOUBLE PRECISION, -- first listed put strike below the price
    ADD COLUMN IF NOT EXISTS option_type          TEXT,
    ADD COLUMN IF NOT EXISTS premium              DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS lot_size             INTEGER,
    ADD COLUMN IF NOT EXISTS open_interest        DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS option_fetched_at    TEXT,
    ADD COLUMN IF NOT EXISTS option_status        TEXT,
    ADD COLUMN IF NOT EXISTS buildup              TEXT,
    ADD COLUMN IF NOT EXISTS fut_price_change_pct DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS fut_oi_change_pct    DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS vwap                 DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS score                INTEGER,
    ADD COLUMN IF NOT EXISTS score_label          TEXT,
    ADD COLUMN IF NOT EXISTS checklist            TEXT,
    ADD COLUMN IF NOT EXISTS pe_suggestions       TEXT,
    ADD COLUMN IF NOT EXISTS stop_loss            DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS target               DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS stop_basis           TEXT,
    ADD COLUMN IF NOT EXISTS first_seen           TEXT,
    ADD COLUMN IF NOT EXISTS atm_iv               DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS details_final        BOOLEAN NOT NULL DEFAULT FALSE, -- option and score columns complete
    ADD COLUMN IF NOT EXISTS outcome              TEXT,
    ADD COLUMN IF NOT EXISTS outcome_date         DATE,
    ADD COLUMN IF NOT EXISTS outcome_price        DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS outcome_r            DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS outcome_updated_at   TIMESTAMP;

-- A day the application did not check live, worked out afterwards from its stored candles.
ALTER TABLE fno_stoch_sell_runs
    ADD COLUMN IF NOT EXISTS rebuilt BOOLEAN NOT NULL DEFAULT FALSE;

CREATE INDEX IF NOT EXISTS idx_fno_stoch_sell_symbol ON fno_stoch_sell_signals(symbol, signal_date);
