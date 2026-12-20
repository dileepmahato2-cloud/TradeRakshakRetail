-- One list of every timeframe the platform knows, per segment (CASH = equity candles, FUTURES = futures
-- candles). Filled by measuring the stored candles (TimeframeRegistryService): a width found in
-- broker_market_candles becomes a STORED row; a DERIVED row is built from a finer stored one and has data
-- when its source has. No screen, rule engine or job lists timeframes in code; they read this table.
-- Super Admin can switch a row off; measuring never switches one back on.
CREATE TABLE IF NOT EXISTS timeframe_registry (
    segment         TEXT        NOT NULL CHECK (segment IN ('CASH', 'FUTURES')),
    code            TEXT        NOT NULL,
    label           TEXT        NOT NULL,
    -- Length used to order and compare widths: minutes for intraday, 1440 a day, 10080 a week, 43200 a month.
    length_minutes  INTEGER     NOT NULL CHECK (length_minutes > 0),
    kind            TEXT        NOT NULL CHECK (kind IN ('STORED', 'DERIVED')),
    source_code     TEXT,
    first_candle    TEXT,
    last_candle     TEXT,
    stocks          INTEGER     NOT NULL DEFAULT 0,
    candles         BIGINT      NOT NULL DEFAULT 0,
    has_data        BOOLEAN     NOT NULL DEFAULT FALSE,
    enabled         BOOLEAN     NOT NULL DEFAULT TRUE,
    checked_at      TIMESTAMPTZ,
    PRIMARY KEY (segment, code),
    CHECK (kind = 'STORED' OR source_code IS NOT NULL)
);

-- The widths built from daily candles. Intraday ones built from finer candles (15m, 30m, 2h, 3h) come
-- with the engine work that can build them; until then they are not offered.
INSERT INTO timeframe_registry (segment, code, label, length_minutes, kind, source_code) VALUES
    ('CASH',    '1W', 'Weekly',  10080, 'DERIVED', '1D'),
    ('CASH',    '1M', 'Monthly', 43200, 'DERIVED', '1D'),
    ('FUTURES', '1W', 'Weekly',  10080, 'DERIVED', '1D'),
    ('FUTURES', '1M', 'Monthly', 43200, 'DERIVED', '1D')
ON CONFLICT (segment, code) DO NOTHING;
