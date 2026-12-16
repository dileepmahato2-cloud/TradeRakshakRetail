-- New Strategy Builder (tools/strategy-builder): strategies, backtests, optimisation, paper trading.
--
-- Only adds: seven new tables and one function. No existing table, column or row is touched.
-- The similar older names (strategies, strategy_versions, backtests, paper_trades) are other things
-- and stay as they are. Undo: db/rollback/postgresql/V94__strategy_builder_v2_down.sql.
--
-- Ids are text: a letter for the kind (S, V, R, O, P) and random characters, so they cannot be
-- guessed one after another. The module tells an optimisation from a strategy by that letter.
--
-- Times of candles, signals and trades are TIMESTAMP without a zone: the clock in India, where a
-- daily candle is its date at 00:00. Times of things people and jobs did are TIMESTAMPTZ.
--
-- JSON a user or the engine wrote is kept as JSON, not JSONB, which would reorder its keys: the same
-- run has to give the same bytes back.
--
-- There is no queue table. A job is a row with status QUEUED; a worker claims the oldest one.

-- ── Strategies ───────────────────────────────────────────────────────────────────────────────────

CREATE TABLE strategy (
    id                  TEXT PRIMARY KEY,
    user_id             BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    name                TEXT        NOT NULL CHECK (char_length(name) BETWEEN 3 AND 80),
    description         TEXT        NOT NULL DEFAULT '' CHECK (char_length(description) <= 500),
    tags                TEXT[]      NOT NULL DEFAULT '{}',
    status              TEXT        NOT NULL DEFAULT 'DRAFT'
                        CHECK (status IN ('DRAFT', 'SAVED', 'BACKTESTED', 'PAPER', 'ARCHIVED')),
    watched             BOOLEAN     NOT NULL DEFAULT FALSE,
    draft_json          JSON,                              -- autosaved work not yet saved as a version
    current_version_id  TEXT,                              -- foreign key below, once the table exists
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at          TIMESTAMPTZ                        -- deleted by its owner: hidden, kept
);
CREATE INDEX ix_strategy_user ON strategy (user_id, status);
-- One name per person among the strategies in use. An archived or deleted one gives its name up.
CREATE UNIQUE INDEX uq_strategy_name ON strategy (user_id, lower(name))
    WHERE deleted_at IS NULL AND status <> 'ARCHIVED';

CREATE TABLE strategy_version (
    id              TEXT PRIMARY KEY,
    strategy_id     TEXT        NOT NULL REFERENCES strategy (id) ON DELETE CASCADE,
    version_no      INTEGER     NOT NULL CHECK (version_no > 0),
    definition_json JSON        NOT NULL,
    meta_json       JSON        NOT NULL,                  -- name, description and tags as they were
    change_note     TEXT        NOT NULL DEFAULT '',
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (strategy_id, version_no)
);
ALTER TABLE strategy ADD CONSTRAINT fk_strategy_current_version
    FOREIGN KEY (current_version_id) REFERENCES strategy_version (id);

-- A version never changes: every run, optimisation and paper session says what it ran by naming one.
CREATE FUNCTION strategy_version_is_final() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Version % of strategy % cannot be changed; save a new one.', OLD.version_no, OLD.strategy_id;
END $$;
CREATE TRIGGER trg_strategy_version_final BEFORE UPDATE ON strategy_version
    FOR EACH ROW EXECUTE FUNCTION strategy_version_is_final();

-- ── Optimisation ─────────────────────────────────────────────────────────────────────────────────

CREATE TABLE optimization_job (
    id                  TEXT PRIMARY KEY,
    user_id             BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    strategy_version_id TEXT        NOT NULL REFERENCES strategy_version (id) ON DELETE CASCADE,
    param_grid_json     JSON        NOT NULL,              -- the parameters and their ranges
    split_json          JSON        NOT NULL,              -- in/out of sample or walk-forward, ranking
    settings_json       JSON        NOT NULL,
    date_from           DATE        NOT NULL,
    date_to             DATE        NOT NULL,
    combinations        INTEGER     NOT NULL CHECK (combinations > 0),
    symbols             TEXT[]      NOT NULL DEFAULT '{}',
    data_source         TEXT        NOT NULL,
    data_snapshot_id    TEXT        NOT NULL,
    status              TEXT        NOT NULL DEFAULT 'QUEUED'
                        CHECK (status IN ('QUEUED', 'RUNNING', 'COMPLETED', 'FAILED', 'CANCELLED')),
    progress            SMALLINT    NOT NULL DEFAULT 0 CHECK (progress BETWEEN 0 AND 100),
    cancel_requested    BOOLEAN     NOT NULL DEFAULT FALSE,
    attempts            SMALLINT    NOT NULL DEFAULT 0,    -- one retry after a restart, then FAILED
    heartbeat_at        TIMESTAMPTZ,                       -- a RUNNING row gone quiet lost its worker
    engine_version      TEXT,
    results_json        JSON,
    warnings_json       JSON,
    error               TEXT,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    started_at          TIMESTAMPTZ,
    finished_at         TIMESTAMPTZ,
    CHECK (date_from <= date_to)
);
CREATE INDEX ix_optimization_job_user ON optimization_job (user_id, created_at DESC);
CREATE INDEX ix_optimization_job_version ON optimization_job (strategy_version_id);
CREATE INDEX ix_optimization_job_open ON optimization_job (created_at) WHERE status IN ('QUEUED', 'RUNNING');
-- One at a time per person, held here so two clicks at once cannot both get through.
CREATE UNIQUE INDEX uq_optimization_job_active ON optimization_job (user_id) WHERE status IN ('QUEUED', 'RUNNING');

-- ── Backtests ────────────────────────────────────────────────────────────────────────────────────

CREATE TABLE backtest_run (
    id                  TEXT PRIMARY KEY,
    user_id             BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    strategy_version_id TEXT        NOT NULL REFERENCES strategy_version (id) ON DELETE CASCADE,
    optimization_job_id TEXT        REFERENCES optimization_job (id) ON DELETE CASCADE,
    settings_json       JSON        NOT NULL,
    date_from           DATE        NOT NULL,
    date_to             DATE        NOT NULL,
    timeframe           TEXT        NOT NULL,
    symbols             TEXT[]      NOT NULL DEFAULT '{}',  -- the ones that passed the coverage check
    data_source         TEXT        NOT NULL,
    data_snapshot_id    TEXT        NOT NULL,
    status              TEXT        NOT NULL DEFAULT 'QUEUED'
                        CHECK (status IN ('QUEUED', 'RUNNING', 'COMPLETED', 'FAILED', 'CANCELLED')),
    progress            SMALLINT    NOT NULL DEFAULT 0 CHECK (progress BETWEEN 0 AND 100),
    cancel_requested    BOOLEAN     NOT NULL DEFAULT FALSE,
    attempts            SMALLINT    NOT NULL DEFAULT 0,
    heartbeat_at        TIMESTAMPTZ,
    engine_version      TEXT,
    metrics_json        JSON,
    equity_json         JSON,
    warnings_json       JSON,
    log_json            JSON,
    error               TEXT,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    started_at          TIMESTAMPTZ,
    finished_at         TIMESTAMPTZ,
    CHECK (date_from <= date_to)
);
CREATE INDEX ix_backtest_run_version ON backtest_run (strategy_version_id, finished_at);
CREATE INDEX ix_backtest_run_user ON backtest_run (user_id, created_at DESC);
CREATE INDEX ix_backtest_run_job ON backtest_run (optimization_job_id) WHERE optimization_job_id IS NOT NULL;
CREATE INDEX ix_backtest_run_open ON backtest_run (created_at) WHERE status IN ('QUEUED', 'RUNNING');

CREATE TABLE backtest_trade (
    id                BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    run_id            TEXT             NOT NULL REFERENCES backtest_run (id) ON DELETE CASCADE,
    trade_no          INTEGER          NOT NULL,
    symbol            TEXT             NOT NULL,
    direction         TEXT             NOT NULL CHECK (direction IN ('LONG', 'SHORT')),
    signal_ts         TIMESTAMP        NOT NULL,
    entry_ts          TIMESTAMP        NOT NULL,
    entry_price       NUMERIC(18, 4)   NOT NULL,
    exit_ts           TIMESTAMP        NOT NULL,
    exit_price        NUMERIC(18, 4)   NOT NULL,
    qty               BIGINT           NOT NULL CHECK (qty > 0),
    sl                NUMERIC(18, 4),
    target            NUMERIC(18, 4),
    exit_reason       TEXT             NOT NULL,
    holding_bars      INTEGER          NOT NULL,
    holding_days      INTEGER          NOT NULL,
    gross_pnl         NUMERIC(18, 2)   NOT NULL,
    charges           NUMERIC(18, 2)   NOT NULL,
    slippage          NUMERIC(18, 2)   NOT NULL,
    net_pnl           NUMERIC(18, 2)   NOT NULL,
    return_pct        DOUBLE PRECISION NOT NULL,
    entry_values_json JSON             NOT NULL,
    exit_values_json  JSON             NOT NULL,
    ambiguous         BOOLEAN          NOT NULL DEFAULT FALSE,
    UNIQUE (run_id, trade_no),
    CHECK (signal_ts <= entry_ts AND entry_ts <= exit_ts)   -- no trade acts before its signal
);
CREATE INDEX ix_backtest_trade_run ON backtest_trade (run_id, entry_ts);

-- ── Paper trading ────────────────────────────────────────────────────────────────────────────────
-- Kept apart from backtests and from paper_trades, the trading module's table. Never an order.

CREATE TABLE paper_session (
    id                   TEXT PRIMARY KEY,
    user_id              BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    strategy_version_id  TEXT        NOT NULL REFERENCES strategy_version (id) ON DELETE CASCADE,
    backtest_run_id      TEXT        REFERENCES backtest_run (id) ON DELETE SET NULL,
    settings_json        JSON        NOT NULL,
    symbols              TEXT[]      NOT NULL,
    feed_source          TEXT        NOT NULL CHECK (feed_source IN ('REPLAY', 'LIVE')),
    start_date           DATE        NOT NULL,
    last_candle          TIMESTAMP,                        -- the last candle this session has read
    candles_processed    INTEGER     NOT NULL DEFAULT 0,
    status               TEXT        NOT NULL DEFAULT 'RUNNING' CHECK (status IN ('RUNNING', 'PAUSED', 'STOPPED')),
    feed_state           TEXT        NOT NULL DEFAULT 'waiting'
                         CHECK (feed_state IN ('live', 'waiting', 'stale', 'paused', 'stopped')),
    feed_note            TEXT        NOT NULL DEFAULT '',
    last_tick_at         TIMESTAMPTZ,
    replay_json          JSON,                             -- demo feed only: speed, simulated outage
    expectation_json     JSON,                             -- the backtest's figures, kept if it is deleted
    metrics_json         JSON,
    equity_json          JSON,
    open_positions_json  JSON,
    pending_orders_json  JSON,
    signals_json         JSON,                             -- the newest 400, with their condition values
    created_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    stopped_at           TIMESTAMPTZ
);
CREATE INDEX ix_paper_session_user ON paper_session (user_id, created_at DESC);
CREATE INDEX ix_paper_session_running ON paper_session (id) WHERE status = 'RUNNING';
-- A version is paper traded once at a time, so /paper/{versionId}/stop names one session.
CREATE UNIQUE INDEX uq_paper_session_active ON paper_session (strategy_version_id) WHERE status <> 'STOPPED';

CREATE TABLE paper_trade (
    id                 BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    session_id         TEXT             NOT NULL REFERENCES paper_session (id) ON DELETE CASCADE,
    trade_no           INTEGER          NOT NULL,
    symbol             TEXT             NOT NULL,
    direction          TEXT             NOT NULL CHECK (direction IN ('LONG', 'SHORT')),
    signal_ts          TIMESTAMP        NOT NULL,
    entry_ts           TIMESTAMP        NOT NULL,
    entry_price        NUMERIC(18, 4)   NOT NULL,
    exit_ts            TIMESTAMP        NOT NULL,
    exit_price         NUMERIC(18, 4)   NOT NULL,
    qty                BIGINT           NOT NULL CHECK (qty > 0),
    sl                 NUMERIC(18, 4),
    target             NUMERIC(18, 4),
    exit_reason        TEXT             NOT NULL,
    holding_bars       INTEGER          NOT NULL,
    holding_days       INTEGER          NOT NULL,
    gross_pnl          NUMERIC(18, 2)   NOT NULL,
    charges            NUMERIC(18, 2)   NOT NULL,
    slippage           NUMERIC(18, 2)   NOT NULL,
    net_pnl            NUMERIC(18, 2)   NOT NULL,
    return_pct         DOUBLE PRECISION NOT NULL,
    entry_values_json  JSON             NOT NULL,          -- the live values the signals were judged on
    exit_values_json   JSON             NOT NULL,
    ambiguous          BOOLEAN          NOT NULL DEFAULT FALSE,
    recorded_at        TIMESTAMPTZ      NOT NULL DEFAULT now(),
    UNIQUE (session_id, trade_no),
    CHECK (signal_ts <= entry_ts AND entry_ts <= exit_ts)
);
CREATE INDEX ix_paper_trade_session ON paper_trade (session_id, entry_ts);
