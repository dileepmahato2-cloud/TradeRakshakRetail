-- Market capitalisation, section 11 of Data Warehouse.
--
-- Market cap (Rs crore) = NSE close x total issued shares / 1,00,00,000, per company (ISIN), per trading
-- day, from NSE's own daily market-cap file. Companies are ranked by their six-month average (Jan-Jun,
-- Jul-Dec): 1-100 Large, 101-250 Mid, 251+ Small. AMFI's official category is kept beside ours, never
-- merged into it. Spec: "NSE market cap calculator - Functional HLD LLD v2".
--
-- Reused, not copied:
--   market_segment (V134)  the one on/off switch per segment; three columns are added below
--   stock_master           company name and ISIN of each NSE symbol
--   amfi_mcap / amfi_mcap_list (V141)  AMFI's official list, uploaded under Scanner settings
--   market_holidays        which weekdays are not trading days
--
-- Additive only. Reversible: db/rollback/postgresql/V143__market_capitalisation_down.sql.

-- ---------------------------------------------------------------- the segment switch, extended
ALTER TABLE market_segment ADD COLUMN IF NOT EXISTS mcap_reader            TEXT;
ALTER TABLE market_segment ADD COLUMN IF NOT EXISTS mcap_validation_source TEXT;
ALTER TABLE market_segment ADD COLUMN IF NOT EXISTS mcap_test_passed_at    TIMESTAMPTZ;

COMMENT ON COLUMN market_segment.mcap_reader            IS 'Market-cap file reader for this segment. NULL: no market cap is calculated here.';
COMMENT ON COLUMN market_segment.mcap_validation_source IS 'What the segment''s market caps are checked against. Required, with a passed test run, before the segment can be switched on.';
COMMENT ON COLUMN market_segment.mcap_test_passed_at    IS 'When a market-cap test run last passed in this segment.';

-- NSE cash is the only segment with a reader. It stays switched on as it already is; its first passed
-- test run fills mcap_test_passed_at. MCX and every other segment get no reader, so they cannot be
-- switched on and nothing is calculated for them.
UPDATE market_segment
   SET mcap_reader = 'NSE_MCAP_FILE',
       mcap_validation_source = 'NSE market-cap file (issue size x close vs NSE''s market cap); AMFI list'
 WHERE exchange_code = 'NSE' AND code = 'CASH' AND mcap_reader IS NULL;

-- ---------------------------------------------------------------- every file received
CREATE TABLE IF NOT EXISTS mcap_source_file (
    id            BIGSERIAL    PRIMARY KEY,
    segment_code  TEXT         NOT NULL,                 -- NSE_CASH
    file_kind     TEXT         NOT NULL,                 -- PR_ZIP, MCAP_CSV, BHAV_CSV
    file_name     TEXT         NOT NULL,
    sha256        CHAR(64)     NOT NULL,
    size_bytes    BIGINT       NOT NULL,
    trade_date    DATE,
    received_via  TEXT         NOT NULL CHECK (received_via IN ('FETCH', 'UPLOAD', 'DROP_FOLDER')),
    received_by   BIGINT,
    received_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    status        TEXT         NOT NULL,                 -- LOADED, FAILED, SKIPPED, REFUSED
    message       TEXT,
    run_id        BIGINT
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_mcap_source_file_sha ON mcap_source_file (segment_code, sha256);
CREATE INDEX IF NOT EXISTS ix_mcap_source_file_date ON mcap_source_file (segment_code, received_at DESC);

-- ---------------------------------------------------------------- one run per segment per day
CREATE TABLE IF NOT EXISTS mcap_run (
    id             BIGSERIAL    PRIMARY KEY,
    segment_code   TEXT         NOT NULL,
    trade_date     DATE         NOT NULL,
    status         TEXT         NOT NULL CHECK (status IN ('STARTED', 'VALIDATED', 'RELEASED', 'FAILED', 'SUPERSEDED', 'TEST_PASSED', 'TEST_FAILED')),
    is_test        BOOLEAN      NOT NULL DEFAULT FALSE,
    rows_in_file   INTEGER,
    rows_stored    INTEGER,
    rows_failed    INTEGER,
    coverage_pct   NUMERIC(7,3),
    max_diff_pct   NUMERIC(14,8),
    error_code     TEXT,
    message        TEXT,
    started_by     BIGINT,
    started_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    finished_at    TIMESTAMPTZ,
    CHECK (NOT is_test OR status IN ('STARTED', 'TEST_PASSED', 'TEST_FAILED', 'FAILED'))
);
-- At most one released run per segment per day; a re-run supersedes the old one in one transaction.
CREATE UNIQUE INDEX IF NOT EXISTS ux_mcap_run_released ON mcap_run (segment_code, trade_date) WHERE status = 'RELEASED';
CREATE INDEX IF NOT EXISTS ix_mcap_run_day ON mcap_run (segment_code, trade_date DESC);

-- ---------------------------------------------------------------- one row per company per run
CREATE TABLE IF NOT EXISTS mcap_daily (
    run_id            BIGINT        NOT NULL REFERENCES mcap_run(id) ON DELETE CASCADE,
    isin              CHAR(12)      NOT NULL,
    symbol            TEXT          NOT NULL,
    series            TEXT          NOT NULL,
    close_price       NUMERIC(18,4) NOT NULL CHECK (close_price > 0),
    last_trade_date   DATE,
    issued_shares     NUMERIC(20,0) NOT NULL CHECK (issued_shares > 0),
    face_value        NUMERIC(12,4),
    published_mcap_rs NUMERIC(28,4) NOT NULL,           -- NSE's own figure, kept only to check ours
    bhav_close        NUMERIC(18,4),                    -- close from sec_bhavdata_full when supplied
    mcap_rs           NUMERIC(38,4) GENERATED ALWAYS AS (close_price * issued_shares) STORED,
    diff_pct          NUMERIC(14,8),
    PRIMARY KEY (run_id, isin)
);
CREATE INDEX IF NOT EXISTS ix_mcap_daily_symbol ON mcap_daily (symbol);

-- ---------------------------------------------------------------- ranking, as of each released day
CREATE TABLE IF NOT EXISTS mcap_ranking (
    run_id             BIGINT        NOT NULL REFERENCES mcap_run(id) ON DELETE CASCADE,
    isin               CHAR(12)      NOT NULL,
    symbol             TEXT,
    company_name       TEXT,
    period_start       DATE          NOT NULL,
    avg_mcap_cr        NUMERIC(28,8) NOT NULL,          -- unrounded; ranks use this
    days               INTEGER       NOT NULL,
    period_days        INTEGER       NOT NULL,
    basis              TEXT          NOT NULL CHECK (basis IN ('DAILY_PRICE', 'AMFI_AVERAGE')),
    rank               INTEGER       NOT NULL,
    category           TEXT          NOT NULL CHECK (category IN ('LARGE', 'MID', 'SMALL')),   -- ours, indicative
    official_rank      INTEGER,
    official_category  TEXT          CHECK (official_category IN ('LARGE', 'MID', 'SMALL')),  -- AMFI's
    amfi_list_id       BIGINT,
    PRIMARY KEY (run_id, isin)
);
CREATE INDEX IF NOT EXISTS ix_mcap_ranking_symbol ON mcap_ranking (run_id, symbol);

-- ---------------------------------------------------------------- every check, with its figures
CREATE TABLE IF NOT EXISTS mcap_validation (
    id          BIGSERIAL     PRIMARY KEY,
    run_id      BIGINT        NOT NULL REFERENCES mcap_run(id) ON DELETE CASCADE,
    code        TEXT          NOT NULL,                 -- E101..E304, W401, I501, PASS
    isin        CHAR(12),
    symbol      TEXT,
    ours        NUMERIC(38,8),
    published   NUMERIC(38,8),
    diff_pct    NUMERIC(14,8),
    passed      BOOLEAN       NOT NULL,
    message     TEXT          NOT NULL
);
CREATE INDEX IF NOT EXISTS ix_mcap_validation_run ON mcap_validation (run_id, passed);

-- ---------------------------------------------------------------- backfill jobs (progress and Stop)
CREATE TABLE IF NOT EXISTS mcap_backfill_job (
    id              BIGSERIAL    PRIMARY KEY,
    segment_code    TEXT         NOT NULL,
    from_date       DATE         NOT NULL,
    to_date         DATE         NOT NULL,
    status          TEXT         NOT NULL CHECK (status IN ('RUNNING', 'DONE', 'STOPPED', 'FAILED')),
    days_total      INTEGER      NOT NULL DEFAULT 0,
    days_done       INTEGER      NOT NULL DEFAULT 0,
    days_loaded     INTEGER      NOT NULL DEFAULT 0,
    days_failed     INTEGER      NOT NULL DEFAULT 0,
    current_day     DATE,
    stop_requested  BOOLEAN      NOT NULL DEFAULT FALSE,
    message         TEXT,
    started_by      BIGINT,
    started_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    finished_at     TIMESTAMPTZ
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_mcap_backfill_running ON mcap_backfill_job (segment_code) WHERE status = 'RUNNING';

-- ---------------------------------------------------------------- settings (editable, no secrets)
INSERT INTO application_settings (category, setting_key, setting_name, setting_value, data_type, default_value,
                                  min_value, max_value, description, is_editable, is_active, display_order, created_at)
SELECT v.category, v.k, v.n, v.val, v.t, v.val, v.mn, v.mx, v.d, 1, 1, v.o, to_char(now() AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM-DD HH24:MI:SS')
FROM (VALUES
    ('MARKET_CAP', 'mcap.run_time_ist',       'Daily run time (IST)',               '19:30',     'STRING',  NULL, NULL, 'First attempt each trading day.', 1),
    ('MARKET_CAP', 'mcap.retry_count',        'Download retries',                   '3',         'INTEGER', '0',  '10', 'Retries after the first attempt.', 2),
    ('MARKET_CAP', 'mcap.retry_minutes',      'Minutes between retries',            '15',        'INTEGER', '1',  '120', 'Wait between download retries.', 3),
    ('MARKET_CAP', 'mcap.allowed_series',     'Series counted',                     'EQ,BE,BZ',  'STRING',  NULL, NULL, 'Main-board series. One figure per company (ISIN); series are never added together.', 4),
    ('MARKET_CAP', 'mcap.tolerance_pct',      'Largest difference from NSE (%)',    '0.01',      'DECIMAL', '0',  '1', 'A company whose calculated market cap differs from NSE''s by more fails the day.', 5),
    ('MARKET_CAP', 'mcap.min_coverage_pct',   'Lowest coverage that can be released (%)', '99.5', 'DECIMAL', '50', '100', 'Share of the file''s companies that must get a market cap.', 6),
    ('MARKET_CAP', 'mcap.row_change_pct',     'Row-count change that stops a run (%)', '5',      'DECIMAL', '0',  '100', 'Compared with the previous released day.', 7),
    ('MARKET_CAP', 'mcap.daily_move_pct',     'One-day move sent for review (%)',   '25',        'DECIMAL', '0',  '1000', 'Usually a split or bonus.', 8),
    ('MARKET_CAP', 'mcap.drop_folder',        'Drop folder',                        'mcap-drop', 'STRING',  NULL, NULL, 'Folder the job reads hand-placed NSE files from, one subfolder per segment (e.g. NSE_CASH). Relative paths are under the app folder.', 9)
) AS v(category, k, n, val, t, mn, mx, d, o)
WHERE NOT EXISTS (SELECT 1 FROM application_settings s WHERE s.setting_key = v.k);

-- ---------------------------------------------------------------- Data Warehouse section 11
-- No new sidebar item: it is a section of Data Warehouse (/data), which keeps data_warehouse.view.
