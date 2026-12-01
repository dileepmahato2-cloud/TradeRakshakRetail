-- A per-session record of how much of the market actually reached the candle table.
--
-- The watchdog already knew this and said it only to the application log, which scrolls away and
-- lives on the server. So on 2026-11-30, when 1,072 of 1,266 subscribed symbols produced no bar
-- all day, there was nothing left afterwards to look at: the session had to be reconstructed by
-- hand from broker_market_candles to find out what had happened. A session that went wrong three
-- weeks ago cannot be diagnosed from a log line nobody was watching at the time.
--
-- One row per trading date and bar width, updated in place as the session runs. Not one row per
-- watchdog pass: at a two-minute cadence that is ~190 rows a day of near-identical text, which
-- buries the one thing the table is for - scanning down the sessions and seeing which were short.
CREATE TABLE IF NOT EXISTS candle_coverage_log (
    id                  BIGSERIAL PRIMARY KEY,
    trade_date          TEXT    NOT NULL,
    interval_minutes    INTEGER NOT NULL,

    -- The bucket the symbol count was measured on. Named, so a reader can tell whether a low
    -- count means a dead feed or simply a bucket that had only just opened.
    measured_bucket     TEXT,

    expected_buckets    INTEGER DEFAULT 0,
    stored_buckets      INTEGER DEFAULT 0,

    symbols_covered     INTEGER DEFAULT 0,
    symbols_subscribed  INTEGER DEFAULT 0,
    -- Stored rather than left to the reader: this is the column the eye scans, and a ratio
    -- recomputed differently by each query is how two screens come to disagree.
    coverage_pct        NUMERIC(6,2),

    health_level        TEXT,
    message             TEXT,

    -- The worst coverage seen during the session, kept alongside the latest. A feed that dies at
    -- 11:00 and recovers at 15:00 looks healthy in a final reading and is not.
    worst_coverage_pct  NUMERIC(6,2),
    worst_at            TEXT,

    first_seen_at       TEXT,
    updated_at          TEXT
);

-- One row per session and width. The upsert in LiveCandleAggregator depends on this.
CREATE UNIQUE INDEX IF NOT EXISTS ux_candle_coverage_day
    ON candle_coverage_log (trade_date, interval_minutes);

CREATE INDEX IF NOT EXISTS ix_candle_coverage_health
    ON candle_coverage_log (health_level, trade_date DESC);
