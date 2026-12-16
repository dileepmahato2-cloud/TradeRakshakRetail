-- Sector history for the Market Intelligence dashboard (design v5, 15.5).
-- Sector scores were computed live and never stored, so there was no history to rotate over and institute
-- logins (30-day lag) had no sector view at all. SectorSnapshotService writes one row per sector per session
-- after the close, from the same scan the Opportunity Scanner shows; a rerun for the same session replaces it.
-- Derived figures only: no prices are copied here (the candles stay in broker_market_candles).
CREATE TABLE IF NOT EXISTS sector_snapshot (
    trade_date                 DATE             NOT NULL,
    sector                     TEXT             NOT NULL,
    stocks                     INTEGER          NOT NULL,
    sector_health_score        DOUBLE PRECISION,
    sector_trend               TEXT,
    relative_strength          DOUBLE PRECISION,
    sector_return_pct          DOUBLE PRECISION,
    pct_above_dma20            DOUBLE PRECISION,
    pct_above_dma50            DOUBLE PRECISION,
    avg_rsi_change             DOUBLE PRECISION,
    buy                        INTEGER,
    hold                       INTEGER,
    sell                       INTEGER,
    early_bullish              INTEGER,
    early_bearish              INTEGER,
    bearish_participation_pct  DOUBLE PRECISION,
    universe                   TEXT,
    computed_at                TIMESTAMP        NOT NULL DEFAULT now(),
    PRIMARY KEY (trade_date, sector)
);

-- Rotation reads one sector back in time; the dashboard reads the newest day on or before a cut-off.
CREATE INDEX IF NOT EXISTS ix_sector_snapshot_sector_date ON sector_snapshot (sector, trade_date DESC);

COMMENT ON TABLE sector_snapshot IS
  'One row per sector per trading session, written after the close by SectorSnapshotService from the Nifty 500 sector scan. trade_date is the session the candles describe, not the day the job ran.';
