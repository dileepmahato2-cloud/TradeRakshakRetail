-- Manual data management: entry, correction, evidence and maker-checker approval.
--
-- Why this is a table and not a direct write path: a manual correction to market data or to a
-- financial figure is the one change nobody else can check. An automated fetch can be re-run
-- against the provider and compared; a hand-typed close cannot. So every manual change is
-- recorded as a PROPOSAL first, carrying what it would overwrite, who proposed it, on what
-- evidence, and who approved it - and only then applied.
--
-- One table, not one per data type. The workflow (draft -> submitted -> approved -> imported,
-- or rejected, or reversed) is identical whether the subject is a daily candle or a quarterly
-- result, and splitting it per type would duplicate the approval logic along with it. What
-- differs per type is the identity of the target and the fields being proposed, so those are
-- the columns that vary: trade_date/timeframe for technical, period/publication_date for
-- fundamental, and the values themselves as JSON.
--
-- Nothing here touches broker_market_candles, stock_master, dhan_instruments, fundamentals or
-- any other existing table. No DROP, no TRUNCATE, no DELETE anywhere in this file, so there is
-- no data to roll back - dropping these two tables reverses it completely.

CREATE TABLE IF NOT EXISTS dw_manual_entry (
    id                      BIGSERIAL PRIMARY KEY,

    -- Quoted by the user and in every error message about this entry.
    entry_code              VARCHAR(40)   NOT NULL,

    institution_id          BIGINT,

    -- ── what is being changed ────────────────────────────────────────────────
    data_category           VARCHAR(20)   NOT NULL,   -- TECHNICAL | FUNDAMENTAL
    data_type               VARCHAR(64)   NOT NULL,   -- DAILY_OHLCV, QUARTERLY_RESULT, ...
    entry_kind              VARCHAR(24)   NOT NULL,   -- NEW_RECORD | CORRECTION | MAPPING_FIX
                                                      -- | SOURCE_FIX
    exchange                VARCHAR(16)   NOT NULL DEFAULT 'NSE',
    symbol                  VARCHAR(64)   NOT NULL,
    instrument_id           VARCHAR(64),

    -- Technical target. NULL for fundamental entries.
    trade_date              VARCHAR(10),
    timeframe               VARCHAR(16),

    -- Fundamental target. NULL for technical entries.
    financial_year          VARCHAR(16),
    period_label            VARCHAR(32),
    -- Kept separate from the period on purpose, and this is the whole point of section 6:
    -- without the date a figure became public there is no way to ask "what was known on this
    -- date", and backtests silently use results published after the trade they influence.
    publication_date        VARCHAR(10),
    -- Consolidated and standalone are different statements about the same company and must
    -- never be compared with each other.
    statement_basis         VARCHAR(16),              -- CONSOLIDATED | STANDALONE

    -- ── the change itself ────────────────────────────────────────────────────
    -- JSON rather than a column per field. The set of fields differs per data type (a candle
    -- has OHLCV, a quarterly result has twenty-odd lines), and a column per field across both
    -- categories would be a table of mostly-NULLs that needs migrating every time a field is
    -- added. Validation reads named keys out of it, so the shape is still checked.
    proposed_values         TEXT          NOT NULL,
    -- The before-image, captured at the moment of application - NOT at proposal time, because
    -- the record can change in between. This is what makes a correction reversible, and what
    -- lets an audit answer "what did this overwrite".
    original_values         TEXT,

    reason_for_change       TEXT,

    -- ── evidence (section 10F) ───────────────────────────────────────────────
    source_name             VARCHAR(255),
    source_type             VARCHAR(64),              -- EXCHANGE_FILE | ANNUAL_REPORT | BROKER
                                                      -- | SCREENSHOT | OTHER
    reference_document      VARCHAR(512),
    document_path           VARCHAR(512),
    source_date             VARCHAR(10),
    remarks                 TEXT,
    -- Explicitly NOT implied by having been saved. The specification is direct about this:
    -- manual data is not verified merely because somebody typed it in.
    verification_status     VARCHAR(20)   NOT NULL DEFAULT 'UNVERIFIED',

    -- ── validation ───────────────────────────────────────────────────────────
    -- Recorded rather than enforced at insert. A row that fails validation is still worth
    -- keeping with its reasons attached, so the user can see what is wrong and fix it; and the
    -- specification forbids silently modifying records that fail validation.
    validation_status       VARCHAR(20)   NOT NULL DEFAULT 'PENDING',  -- PENDING|VALID|INVALID
    validation_errors       TEXT,

    -- ── workflow ─────────────────────────────────────────────────────────────
    status                  VARCHAR(20)   NOT NULL DEFAULT 'DRAFT',
    -- DRAFT | SUBMITTED | PENDING_REVIEW | APPROVED | REJECTED | IMPORTED | REVERSED

    -- Maker-checker. Set per entry, not globally, so a price correction can demand a second
    -- pair of eyes while a remark fix does not.
    requires_maker_checker  SMALLINT      NOT NULL DEFAULT 1,

    created_by              BIGINT,
    submitted_by            BIGINT,
    reviewed_by             BIGINT,
    imported_by             BIGINT,
    reversed_by             BIGINT,

    created_at              TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    submitted_at            TIMESTAMP,
    reviewed_at             TIMESTAMP,
    imported_at             TIMESTAMP,
    reversed_at             TIMESTAMP,
    updated_at              TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,

    approval_remarks        TEXT,

    -- ── bulk upload grouping ─────────────────────────────────────────────────
    -- A spreadsheet becomes many rows that are reviewed together. row_number is the row in the
    -- user's own file, so a validation error can name the line they need to fix rather than an
    -- internal id they have never seen.
    batch_id                BIGINT,
    row_number              INTEGER,

    -- Links a correction to the operation that produced the bad record, where there was one.
    operation_id            BIGINT
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_dw_manual_entry_code ON dw_manual_entry (entry_code);

-- The dashboard and the queues: "entries in this status, newest first".
CREATE INDEX IF NOT EXISTS idx_dw_manual_status   ON dw_manual_entry (status, id DESC);
CREATE INDEX IF NOT EXISTS idx_dw_manual_symbol   ON dw_manual_entry (symbol, data_category, status);
CREATE INDEX IF NOT EXISTS idx_dw_manual_batch    ON dw_manual_entry (batch_id, row_number);
CREATE INDEX IF NOT EXISTS idx_dw_manual_creator  ON dw_manual_entry (created_by, status);
CREATE INDEX IF NOT EXISTS idx_dw_manual_scope    ON dw_manual_entry (institution_id, status, id DESC);

-- Finding a pending proposal for the same target, so two people cannot queue conflicting
-- corrections to one candle without seeing each other's.
CREATE INDEX IF NOT EXISTS idx_dw_manual_target
    ON dw_manual_entry (exchange, symbol, data_type, COALESCE(trade_date, ''), status);


-- ─────────────────────────────────────────────────────────────────────────────────────────
--  Bulk upload batches.
--
--  A batch is one spreadsheet. It exists so the ten-step upload workflow has something to
--  attach its counts and its report to, and so a user can abandon a whole file without
--  touching the rows they uploaded yesterday.
-- ─────────────────────────────────────────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS dw_manual_batch (
    id                      BIGSERIAL PRIMARY KEY,
    batch_code              VARCHAR(40)   NOT NULL,
    institution_id          BIGINT,
    created_by              BIGINT,

    data_category           VARCHAR(20)   NOT NULL,
    data_type               VARCHAR(64)   NOT NULL,
    exchange                VARCHAR(16)   NOT NULL DEFAULT 'NSE',

    file_name               VARCHAR(512),
    file_format             VARCHAR(16),              -- CSV | XLSX
    total_rows              INTEGER       NOT NULL DEFAULT 0,

    -- The preview counts the specification asks to show before anything is committed. Stored
    -- so the report can be reopened later rather than recomputed against data that has since
    -- moved on.
    new_rows                INTEGER       NOT NULL DEFAULT 0,
    existing_rows           INTEGER       NOT NULL DEFAULT 0,
    duplicate_rows          INTEGER       NOT NULL DEFAULT 0,
    invalid_rows            INTEGER       NOT NULL DEFAULT 0,
    excluded_rows           INTEGER       NOT NULL DEFAULT 0,
    imported_rows           INTEGER       NOT NULL DEFAULT 0,

    status                  VARCHAR(20)   NOT NULL DEFAULT 'UPLOADED',
    -- UPLOADED | VALIDATED | SUBMITTED | PARTIALLY_IMPORTED | IMPORTED | REJECTED | CANCELLED

    message                 TEXT,
    created_at              TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at              TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_dw_manual_batch_code ON dw_manual_batch (batch_code);
CREATE INDEX IF NOT EXISTS idx_dw_manual_batch_scope
    ON dw_manual_batch (institution_id, status, id DESC);
