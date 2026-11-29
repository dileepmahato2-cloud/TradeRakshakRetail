-- Data quality issue register.
--
-- A detected problem becomes a ROW, not an automatic repair. The brief is explicit that
-- unusual but potentially valid market or financial values must not be deleted automatically,
-- and that is not caution for its own sake: a 40% single-day move looks like bad data and is
-- sometimes a real event, while a missing session looks like a gap and is sometimes a stock
-- that had not listed yet. Both need a person, so the detector's job is to find and describe,
-- and the fixing goes through the manual-correction path with its approval and audit trail.
--
-- Issues are keyed by their own fingerprint so re-running a scan updates the existing row
-- rather than filing the same problem again every time - otherwise the register fills with
-- thousands of copies of one issue and stops being readable, which is the usual way a
-- quality dashboard becomes ignored.
--
-- Nothing here touches broker_market_candles or any other existing table. No DROP, no
-- TRUNCATE, no DELETE: dropping this table reverses the migration completely.

CREATE TABLE IF NOT EXISTS dw_quality_issue (
    id                      BIGSERIAL PRIMARY KEY,
    issue_code              VARCHAR(48)   NOT NULL,

    institution_id          BIGINT,

    -- The fingerprint that makes a re-scan idempotent: same problem, same row.
    -- Built from issue_type + exchange + symbol + data_type + the affected date or period.
    fingerprint             VARCHAR(255)  NOT NULL,

    issue_type              VARCHAR(48)   NOT NULL,
    -- MISSING_TECHNICAL | MISSING_FUNDAMENTAL | DUPLICATE_RECORD | INVALID_OHLC
    -- | INCORRECT_DATE | MISSING_SESSION | INSTRUMENT_MAPPING | FINANCIAL_PERIOD_MISMATCH
    -- | STATEMENT_BASIS_MISMATCH | INCORRECT_UNITS | MISSING_PUBLICATION_DATE
    -- | SOURCE_MISMATCH | INCOMPLETE_HISTORY

    data_category           VARCHAR(20)   NOT NULL,   -- TECHNICAL | FUNDAMENTAL
    data_type               VARCHAR(64),
    exchange                VARCHAR(16)   NOT NULL DEFAULT 'NSE',
    symbol                  VARCHAR(64),

    -- Whichever applies: a trading date, or a financial period.
    affected_date           VARCHAR(10),
    affected_period         VARCHAR(32),

    description             TEXT          NOT NULL,
    -- INFO | LOW | MEDIUM | HIGH | CRITICAL. Severity reflects how confident the detector is
    -- that this is WRONG, not how large the number is - a big move is not a big problem.
    severity                VARCHAR(16)   NOT NULL DEFAULT 'MEDIUM',
    recommended_action      VARCHAR(64),
    -- CORRECT_MANUALLY | RETRY_FETCH | FETCH_REMAINING | REVIEW | RESOLVE_DUPLICATES
    -- | CHECK_MAPPING | NO_ACTION

    -- Evidence the detector saw, so a reviewer does not have to re-run the query by hand.
    detail                  TEXT,
    occurrences             INTEGER       NOT NULL DEFAULT 1,

    status                  VARCHAR(20)   NOT NULL DEFAULT 'OPEN',
    -- OPEN | ACKNOWLEDGED | IN_PROGRESS | RESOLVED | IGNORED
    assigned_to             BIGINT,
    -- Required when a problem is dismissed: an issue ignored without a stated reason is
    -- indistinguishable later from one nobody looked at.
    ignore_reason           TEXT,
    resolution_note         TEXT,

    -- Links to the correction or the operation that addresses it, where there is one.
    manual_entry_id         BIGINT,
    operation_id            BIGINT,

    first_detected_at       TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_detected_at        TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    resolved_at             TIMESTAMP,
    updated_at              TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    resolved_by             BIGINT
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_dw_quality_fingerprint ON dw_quality_issue (fingerprint);
CREATE UNIQUE INDEX IF NOT EXISTS ux_dw_quality_code        ON dw_quality_issue (issue_code);

CREATE INDEX IF NOT EXISTS idx_dw_quality_open
    ON dw_quality_issue (status, severity, id DESC);
CREATE INDEX IF NOT EXISTS idx_dw_quality_symbol
    ON dw_quality_issue (symbol, issue_type, status);
CREATE INDEX IF NOT EXISTS idx_dw_quality_type
    ON dw_quality_issue (issue_type, status);
CREATE INDEX IF NOT EXISTS idx_dw_quality_scope
    ON dw_quality_issue (institution_id, status, id DESC);


-- A record of each scan, so "nothing was found" can be told apart from "nothing has run".
-- Those look identical on a dashboard and mean opposite things.
CREATE TABLE IF NOT EXISTS dw_quality_scan (
    id                      BIGSERIAL PRIMARY KEY,
    scan_code               VARCHAR(40)   NOT NULL,
    institution_id          BIGINT,
    started_by              BIGINT,

    scope                   VARCHAR(64)   NOT NULL,   -- which detectors ran
    from_date               VARCHAR(10),
    to_date                 VARCHAR(10),

    status                  VARCHAR(20)   NOT NULL DEFAULT 'RUNNING',
    -- RUNNING | COMPLETED | FAILED

    rows_examined           BIGINT        NOT NULL DEFAULT 0,
    issues_found            INTEGER       NOT NULL DEFAULT 0,
    issues_new              INTEGER       NOT NULL DEFAULT 0,
    issues_recurring        INTEGER       NOT NULL DEFAULT 0,
    message                 TEXT,

    started_at              TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at            TIMESTAMP,
    duration_ms             BIGINT
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_dw_quality_scan_code ON dw_quality_scan (scan_code);
CREATE INDEX IF NOT EXISTS idx_dw_quality_scan_scope
    ON dw_quality_scan (institution_id, id DESC);
