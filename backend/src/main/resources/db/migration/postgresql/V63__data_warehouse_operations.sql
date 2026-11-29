-- Durable record of every Data Warehouse operation, and the checkpoints it can resume from.
--
-- Why this exists: operations started through POST /data/activity/fetch lived only in
-- DataController's `userActivities` ConcurrentHashMap. A restart, a crash or a redeploy lost
-- the operation completely - so there was nothing to detect as interrupted, and nothing to
-- resume from. An operation that vanishes is indistinguishable from one that never ran, and
-- on this installation that is exactly how four trading days of market data went missing
-- without anyone being told.
--
-- This is deliberately NOT a replacement for dhan_historical_jobs / dhan_backfill_batches.
-- Those two already model the Dhan historical backfill well and have live rows (21 jobs, 146
-- batches) that the backfill UI reads. They become ONE KIND of operation recorded here, linked
-- by source_job_id, rather than being migrated away or duplicated. Nothing is copied out of
-- them; this table carries the generic operation envelope that every data type can share.
--
-- Nothing in this migration touches broker_market_candles, stock_master, dhan_instruments or
-- any other existing table: it only adds two new ones. There is no DROP, no TRUNCATE and no
-- DELETE anywhere in this file, so it cannot destroy history and needs no rollback of data.
-- To roll the schema back, drop these two tables; nothing else references them.

CREATE TABLE IF NOT EXISTS dw_operation (
    id                      BIGSERIAL PRIMARY KEY,

    -- Shown to the user and quoted in every error message, so it must be stable and readable.
    -- Not the primary key: the key is an implementation detail and may differ per environment.
    operation_code          VARCHAR(40)   NOT NULL,

    user_id                 BIGINT,
    institution_id          BIGINT,

    -- Exchange and segment are columns from the start, defaulted to NSE, so adding BSE, MCX,
    -- NASDAQ or a crypto venue later needs rows and a provider - not a migration and not a
    -- second set of tables.
    exchange                VARCHAR(16)   NOT NULL DEFAULT 'NSE',
    segment                 VARCHAR(32),

    -- TECHNICAL or FUNDAMENTAL. Kept separate from data_type so the two categories can be
    -- reported and managed independently, which the specification requires.
    data_category           VARCHAR(20)   NOT NULL,
    data_type               VARCHAR(64)   NOT NULL,

    operation_type          VARCHAR(32)   NOT NULL,   -- FULL | INCREMENTAL | REMAINING | RETRY | MANUAL_IMPORT
    timeframe               VARCHAR(16),
    provider                VARCHAR(64),

    -- The requested scope, preserved verbatim. A recovery attempt must resume the ORIGINAL
    -- range, not today's defaults, so these are never recalculated after the operation starts.
    instrument_scope        VARCHAR(32),               -- ALL | SELECTED | FILTERED
    instrument_filter       TEXT,
    from_date               VARCHAR(10),
    to_date                 VARCHAR(10),

    status                  VARCHAR(24)   NOT NULL,    -- QUEUED | RUNNING | COMPLETED | PARTIALLY_COMPLETED
                                                       -- | INTERRUPTED | FAILED | CANCELLED | AWAITING_REVIEW
    -- NULLABLE on purpose, and the UI must show an indeterminate bar when it is null.
    -- The specification says twice not to invent record estimates, and a percentage computed
    -- from a guessed total is a fabricated number presented as measurement.
    total_expected          BIGINT,

    total_instruments       INTEGER       NOT NULL DEFAULT 0,
    processed_instruments   INTEGER       NOT NULL DEFAULT 0,
    successful_instruments  INTEGER       NOT NULL DEFAULT 0,
    failed_instruments      INTEGER       NOT NULL DEFAULT 0,
    skipped_instruments     INTEGER       NOT NULL DEFAULT 0,

    records_fetched         BIGINT        NOT NULL DEFAULT 0,
    records_saved           BIGINT        NOT NULL DEFAULT 0,
    records_duplicate       BIGINT        NOT NULL DEFAULT 0,
    records_invalid         BIGINT        NOT NULL DEFAULT 0,
    records_failed          BIGINT        NOT NULL DEFAULT 0,

    current_symbol          VARCHAR(64),
    message                 TEXT,

    -- Why it stopped, in the system's words, plus the reason code so it can be counted.
    interruption_reason     VARCHAR(64),               -- NETWORK | API_TIMEOUT | API_UNAVAILABLE | RATE_LIMIT
                                                       -- | SERVER_RESTART | DB_FAILURE | PARTIAL_RESPONSE
                                                       -- | CANCELLED | SESSION_EXPIRED | UNKNOWN
    interruption_detail     TEXT,
    interrupted_at          TIMESTAMP,

    -- Recovery lineage. A recovery attempt is its own operation row pointing at the original,
    -- so the audit trail keeps both the first attempt and every retry instead of overwriting
    -- the first one's outcome.
    parent_operation_id     BIGINT,
    recovery_attempt        INTEGER       NOT NULL DEFAULT 0,

    -- Links this envelope to the existing backfill job, where that is what is running.
    source_job_id           BIGINT,

    stop_requested          SMALLINT      NOT NULL DEFAULT 0,

    started_at              TIMESTAMP,
    last_progress_at        TIMESTAMP,                 -- how staleness is detected after a restart
    completed_at            TIMESTAMP,
    created_at              TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at              TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- The code a user quotes must resolve to exactly one operation.
CREATE UNIQUE INDEX IF NOT EXISTS ux_dw_operation_code ON dw_operation (operation_code);

-- The Monitor's tabs are "operations of this status, newest first", per user.
CREATE INDEX IF NOT EXISTS idx_dw_operation_status  ON dw_operation (status, id DESC);
CREATE INDEX IF NOT EXISTS idx_dw_operation_user    ON dw_operation (user_id, institution_id, id DESC);
CREATE INDEX IF NOT EXISTS idx_dw_operation_parent  ON dw_operation (parent_operation_id);
CREATE INDEX IF NOT EXISTS idx_dw_operation_job     ON dw_operation (source_job_id);

-- Used by the duplicate-job guard: "is this user already running this exact thing".
CREATE INDEX IF NOT EXISTS idx_dw_operation_running
    ON dw_operation (user_id, data_category, data_type, status);


-- ─────────────────────────────────────────────────────────────────────────────────────────
--  Checkpoints: the unit of work that can be resumed.
--
--  One row per (operation, instrument) - and per date window where the fetch is chunked, which
--  is how the Dhan backfill already slices a long range into months. Resuming means "give me
--  this operation's checkpoints that are not DONE", so the grain of this table is exactly the
--  grain at which work is not repeated.
--
--  A checkpoint is written BEFORE the work and updated after, so a process killed mid-chunk
--  leaves that chunk as PENDING or RUNNING rather than silently appearing finished.
-- ─────────────────────────────────────────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS dw_operation_checkpoint (
    id                      BIGSERIAL PRIMARY KEY,
    operation_id            BIGINT        NOT NULL,

    exchange                VARCHAR(16)   NOT NULL DEFAULT 'NSE',
    symbol                  VARCHAR(64)   NOT NULL,
    data_type               VARCHAR(64)   NOT NULL,
    timeframe               VARCHAR(16),

    -- The slice of time this checkpoint covers. NULL for data that is not date-ranged, such as
    -- an instrument-master refresh or a shareholding snapshot.
    chunk_index             INTEGER,
    chunk_label             VARCHAR(32),
    from_date               VARCHAR(10),
    to_date                 VARCHAR(10),

    -- PENDING -> RUNNING -> DONE | FAILED | SKIPPED
    -- DONE is the ONLY status that excludes a checkpoint from a remaining-data fetch. RUNNING
    -- is treated as not done, because a process that died while RUNNING did not finish.
    status                  VARCHAR(16)   NOT NULL DEFAULT 'PENDING',

    records_fetched         BIGINT        NOT NULL DEFAULT 0,
    records_saved           BIGINT        NOT NULL DEFAULT 0,
    records_duplicate       BIGINT        NOT NULL DEFAULT 0,
    records_invalid         BIGINT        NOT NULL DEFAULT 0,
    records_failed          BIGINT        NOT NULL DEFAULT 0,

    attempt_count           INTEGER       NOT NULL DEFAULT 0,
    last_error_code         VARCHAR(64),
    last_error              TEXT,

    started_at              TIMESTAMP,
    completed_at            TIMESTAMP,
    created_at              TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at              TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT fk_dw_checkpoint_operation
        FOREIGN KEY (operation_id) REFERENCES dw_operation (id) ON DELETE CASCADE
);

-- One checkpoint per unit of work. This is what makes a resume idempotent: re-running an
-- operation cannot create a second checkpoint for work already recorded, so the same chunk
-- cannot be counted - or fetched - twice.
CREATE UNIQUE INDEX IF NOT EXISTS ux_dw_checkpoint_unit
    ON dw_operation_checkpoint (operation_id, exchange, symbol, data_type,
                                COALESCE(timeframe, ''), COALESCE(chunk_index, -1));

-- "What is left to do for this operation", the query Fetch Remaining Data runs.
CREATE INDEX IF NOT EXISTS idx_dw_checkpoint_pending
    ON dw_operation_checkpoint (operation_id, status);

CREATE INDEX IF NOT EXISTS idx_dw_checkpoint_symbol
    ON dw_operation_checkpoint (symbol, data_type, status);
