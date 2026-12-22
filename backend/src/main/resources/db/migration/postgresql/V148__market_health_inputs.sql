-- Inputs for Sector Strength, the Health Score and Stock Picks (docs/03).
--
-- No second copy of any feed: the NSE delivery file (sec_bhavdata_full) goes into the existing master
-- table broker_delivery_volumes, with broker_name 'nse' (as the existing delivery import writes it), widened by the columns that file carries.
ALTER TABLE broker_delivery_volumes ADD COLUMN IF NOT EXISTS series      VARCHAR(5);
ALTER TABLE broker_delivery_volumes ADD COLUMN IF NOT EXISTS prev_close  DOUBLE PRECISION;
ALTER TABLE broker_delivery_volumes ADD COLUMN IF NOT EXISTS open_price  DOUBLE PRECISION;
ALTER TABLE broker_delivery_volumes ADD COLUMN IF NOT EXISTS high_price  DOUBLE PRECISION;
ALTER TABLE broker_delivery_volumes ADD COLUMN IF NOT EXISTS low_price   DOUBLE PRECISION;
ALTER TABLE broker_delivery_volumes ADD COLUMN IF NOT EXISTS close_price DOUBLE PRECISION;
ALTER TABLE broker_delivery_volumes ADD COLUMN IF NOT EXISTS avg_price   DOUBLE PRECISION;
ALTER TABLE broker_delivery_volumes ADD COLUMN IF NOT EXISTS traded_value DOUBLE PRECISION;   -- rupees
ALTER TABLE broker_delivery_volumes ADD COLUMN IF NOT EXISTS total_trades BIGINT;
CREATE INDEX IF NOT EXISTS ix_bdv_nse_date ON broker_delivery_volumes(trade_date) WHERE broker_name = 'nse';

-- NSE industry classification, uploaded by an Admin. Earlier versions are kept (effective_from).
CREATE TABLE IF NOT EXISTS industry_classification (
    symbol         VARCHAR(40) NOT NULL,
    effective_from DATE NOT NULL,
    isin           VARCHAR(20),
    company_name   VARCHAR(300),
    macro_sector   VARCHAR(120),
    sector         VARCHAR(120),
    industry       VARCHAR(160),
    basic_industry VARCHAR(160),
    uploaded_by    BIGINT NOT NULL,
    uploaded_at    TIMESTAMP NOT NULL DEFAULT now(),
    PRIMARY KEY (symbol, effective_from)
);

-- NSE participant-wise open interest (fao_participant_oi), one row per client type per day.
CREATE TABLE IF NOT EXISTS participant_oi (
    trade_date            DATE NOT NULL,
    client_type           VARCHAR(20) NOT NULL,         -- Client, DII, FII, Pro, TOTAL
    fut_index_long        BIGINT, fut_index_short BIGINT,
    fut_stock_long        BIGINT, fut_stock_short BIGINT,
    opt_index_call_long   BIGINT, opt_index_put_long  BIGINT,
    opt_index_call_short  BIGINT, opt_index_put_short BIGINT,
    total_long            BIGINT, total_short BIGINT,
    loaded_at             TIMESTAMP NOT NULL DEFAULT now(),
    PRIMARY KEY (trade_date, client_type)
);

-- One row per day of the six Health Score inputs. Each is filled by its loader; null = not loaded.
CREATE TABLE IF NOT EXISTS hs_raw_inputs (
    trade_date          DATE PRIMARY KEY,
    fii_idx_fut_long    BIGINT, fii_idx_fut_short BIGINT,
    india_vix           DOUBLE PRECISION,
    skew                DOUBLE PRECISION,
    skew_detail         JSONB,                          -- expiry, spot, strikes and IVs behind the skew
    nifty500_close      DOUBLE PRECISION,
    advances INTEGER, declines INTEGER, adv_volume BIGINT, dec_volume BIGINT,
    pct_near_52w_high   DOUBLE PRECISION, pct_near_52w_low DOUBLE PRECISION,
    breadth_universe    INTEGER,                        -- Nifty 500 members found that day
    gold_price          DOUBLE PRECISION,
    source_files        JSONB NOT NULL DEFAULT '{}',
    updated_at          TIMESTAMP NOT NULL DEFAULT now()
);

-- Daily and backfill runs, with their states (docs/02 "Job state machine").
CREATE TABLE IF NOT EXISTS mh_job_runs (
    run_id      VARCHAR(40) PRIMARY KEY,
    job         VARCHAR(40) NOT NULL,                   -- DAILY, BACKFILL, SECTORS, HEALTH, LEVELS, PICKS
    scope       VARCHAR(80) NOT NULL DEFAULT 'ALL',
    trade_date  DATE,
    state       VARCHAR(20) NOT NULL,
    attempt     SMALLINT NOT NULL DEFAULT 1,
    missing     TEXT,
    error       TEXT,
    detail      JSONB,
    started_by  BIGINT,
    started_at  TIMESTAMP NOT NULL DEFAULT now(),
    finished_at TIMESTAMP
);
CREATE INDEX IF NOT EXISTS ix_mh_job_runs_job ON mh_job_runs(job, started_at DESC);

-- One row per file and day of a backfill, so a stopped run resumes and failed days can be retried.
CREATE TABLE IF NOT EXISTS mh_backfill_items (
    run_id     VARCHAR(40) NOT NULL,
    dataset    VARCHAR(30) NOT NULL,                    -- INDEX_CLOSE, DELIVERY, PARTICIPANT_OI, FO_BHAVCOPY
    trade_date DATE NOT NULL,
    status     VARCHAR(20) NOT NULL DEFAULT 'PENDING',  -- PENDING, DONE, ALREADY, NO_FILE, FAILED, SKIPPED
    rows_saved INTEGER NOT NULL DEFAULT 0,
    message    TEXT,
    updated_at TIMESTAMP NOT NULL DEFAULT now(),
    PRIMARY KEY (run_id, dataset, trade_date)
);
