-- F&O Volume: the Backtesting study. Seven tables, nothing altered or dropped.
--
-- The study screens F&O stocks on the volume conditions the live scan already applies, computes
-- Stochastic RSI over history, and walks every opening x closing rule pair to see which held up.
-- Design and the measurements behind it: docs/enhancement/10-fno-short-backtest-design.md.
--
-- WHY NO MARKET DATA IS COPIED. Bars are read from broker_market_candles at run time. One master
-- table per broker feed is the standing rule, and a second copy of 3.7 million candles would drift
-- from the first the day a backfill corrected it.
--
-- WHY THE RUN SNAPSHOTS ITS CONFIGURATION. fno_bt_run keeps config_json, and fno_bt_universe_symbol
-- keeps the symbols the run actually used. Without them, editing a configuration silently rewrites
-- the history of every result produced under the old one, and a result nobody can reproduce is
-- worse than no result. The configuration tables stay editable; the run keeps what it ran.
--
-- WHAT THE UNIVERSE SNAPSHOT CANNOT FIX. dhan_instruments holds expiries from 2026-11-23 onward
-- only, so for dates before that the universe is today's F&O list applied backwards - survivorship
-- bias that no snapshot undoes. The snapshot makes a run reproducible, not unbiased; the screen
-- says so.
--
-- GROWTH. fno_bt_trade is the only table that grows fast: 36 combinations x 234 stocks over 416
-- sessions is tens of thousands of rows a run. Metrics are small and kept; trades are pruned to the
-- most recent runs per owner by the application, which is why the index is on (combination_id).
--
-- Reversible: db/rollback/postgresql/V140__fno_backtest_study_down.sql.

-- ─────────────────────────────────────────────────────────────── configuration

CREATE TABLE IF NOT EXISTS fno_bt_config (
    id              BIGSERIAL PRIMARY KEY,
    owner_user_id   BIGINT       NOT NULL,
    name            TEXT         NOT NULL,
    description     TEXT,
    is_default      BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at      TIMESTAMP    NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP    NOT NULL DEFAULT NOW(),
    CONSTRAINT fno_bt_config_name_per_owner UNIQUE (owner_user_id, name)
);

-- Every scalar setting as a row rather than a column: the brief allows conditions and parameters to
-- be added from the screen, and a column per parameter would need a migration each time someone
-- wants one more. data_type is what the screen renders and what the reader is validated against.
CREATE TABLE IF NOT EXISTS fno_bt_config_param (
    config_id       BIGINT       NOT NULL REFERENCES fno_bt_config(id) ON DELETE CASCADE,
    param_key       TEXT         NOT NULL,
    param_value     TEXT,
    data_type       TEXT         NOT NULL DEFAULT 'STRING'
                    CHECK (data_type IN ('STRING','INT','DOUBLE','BOOLEAN','DATE','LIST')),
    PRIMARY KEY (config_id, param_key)
);

-- Opening and closing rules. side says which builder it belongs to; the two are separate screens but
-- one shape, because "%K crosses below 80" and "%K crosses above 30" differ only in operator and
-- level, and two tables would mean two evaluators that could disagree.
--
-- group_no and any_of carry the nesting the brief asks for: rules sharing a group_no combine by that
-- group's any_of, and the groups combine by the configuration's own setting.
CREATE TABLE IF NOT EXISTS fno_bt_condition (
    id              BIGSERIAL PRIMARY KEY,
    config_id       BIGINT       NOT NULL REFERENCES fno_bt_config(id) ON DELETE CASCADE,
    side            TEXT         NOT NULL CHECK (side IN ('OPEN','CLOSE','SCREEN')),
    left_operand    TEXT         NOT NULL,
    operator        TEXT         NOT NULL,
    right_operand   TEXT,
    level_value     DOUBLE PRECISION,
    guard_level     DOUBLE PRECISION,
    group_no        INTEGER      NOT NULL DEFAULT 0,
    any_of          BOOLEAN      NOT NULL DEFAULT FALSE,
    sort_order      INTEGER      NOT NULL DEFAULT 0,
    enabled         BOOLEAN      NOT NULL DEFAULT TRUE,
    label           TEXT
);

CREATE INDEX IF NOT EXISTS idx_fno_bt_condition_config ON fno_bt_condition(config_id, side, sort_order);

-- ───────────────────────────────────────────────────────────────────── the run

CREATE TABLE IF NOT EXISTS fno_bt_run (
    id                  BIGSERIAL PRIMARY KEY,
    config_id           BIGINT      REFERENCES fno_bt_config(id) ON DELETE SET NULL,
    config_name         TEXT        NOT NULL,
    config_json         TEXT        NOT NULL,
    timeframe           TEXT        NOT NULL,
    from_date           DATE        NOT NULL,
    to_date             DATE        NOT NULL,
    status              TEXT        NOT NULL DEFAULT 'QUEUED'
                        CHECK (status IN ('QUEUED','RUNNING','DONE','STOPPED','FAILED')),
    -- Progress is reported, not guessed: total_units is combinations x symbols, set before work
    -- starts, and done_units counts up. A bar that invents its own percentage is worse than none.
    total_units         INTEGER     NOT NULL DEFAULT 0,
    done_units          INTEGER     NOT NULL DEFAULT 0,
    symbols_requested   INTEGER     NOT NULL DEFAULT 0,
    symbols_evaluated   INTEGER     NOT NULL DEFAULT 0,
    symbols_no_data     INTEGER     NOT NULL DEFAULT 0,
    symbols_warmup_short INTEGER    NOT NULL DEFAULT 0,
    combinations        INTEGER     NOT NULL DEFAULT 0,
    sessions_in_range   INTEGER     NOT NULL DEFAULT 0,
    -- Set when the reader asked to stop, so a stopped run is never mistaken for a finished one.
    stop_requested      BOOLEAN     NOT NULL DEFAULT FALSE,
    message             TEXT,
    owner_user_id       BIGINT      NOT NULL,
    started_at          TIMESTAMP   NOT NULL DEFAULT NOW(),
    finished_at         TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_fno_bt_run_owner ON fno_bt_run(owner_user_id, started_at DESC);

-- The symbols the run actually used, so the result stays reproducible when the F&O list changes.
CREATE TABLE IF NOT EXISTS fno_bt_universe_symbol (
    run_id          BIGINT  NOT NULL REFERENCES fno_bt_run(id) ON DELETE CASCADE,
    symbol          TEXT    NOT NULL,
    -- Why a symbol produced nothing, so "no trades" can be told apart from "no data".
    outcome         TEXT    NOT NULL DEFAULT 'EVALUATED'
                    CHECK (outcome IN ('EVALUATED','NO_DATA','WARMUP_SHORT','NO_QUALIFYING_SESSION')),
    PRIMARY KEY (run_id, symbol)
);

-- ──────────────────────────────────────────────────────────── results per pair

CREATE TABLE IF NOT EXISTS fno_bt_combination (
    id                  BIGSERIAL PRIMARY KEY,
    run_id              BIGINT      NOT NULL REFERENCES fno_bt_run(id) ON DELETE CASCADE,
    open_rule           TEXT        NOT NULL,
    close_rule          TEXT        NOT NULL,
    -- The sixteen figures of the brief's section 11.
    total_trades        INTEGER     NOT NULL DEFAULT 0,
    winning_trades      INTEGER     NOT NULL DEFAULT 0,
    losing_trades       INTEGER     NOT NULL DEFAULT 0,
    win_rate_pct        DOUBLE PRECISION,
    gross_profit        DOUBLE PRECISION NOT NULL DEFAULT 0,
    gross_loss          DOUBLE PRECISION NOT NULL DEFAULT 0,
    net_profit          DOUBLE PRECISION NOT NULL DEFAULT 0,
    avg_profit_per_win  DOUBLE PRECISION,
    avg_loss_per_loss   DOUBLE PRECISION,
    -- NULL, never infinity: with no losing trade the ratio has no value, and a screen that prints
    -- a huge number there invites someone to rank by it.
    profit_factor       DOUBLE PRECISION,
    risk_reward         DOUBLE PRECISION,
    max_drawdown        DOUBLE PRECISION NOT NULL DEFAULT 0,
    avg_holding_bars    DOUBLE PRECISION,
    avg_holding_days    DOUBLE PRECISION,
    max_consec_wins     INTEGER     NOT NULL DEFAULT 0,
    max_consec_losses   INTEGER     NOT NULL DEFAULT 0,
    total_charges       DOUBLE PRECISION NOT NULL DEFAULT 0,
    -- The same figures over the first and second half of the range, so a pair that only worked in
    -- one half cannot hide inside a single average.
    in_sample_net       DOUBLE PRECISION,
    in_sample_trades    INTEGER,
    out_sample_net      DOUBLE PRECISION,
    out_sample_trades   INTEGER,
    CONSTRAINT fno_bt_combination_pair UNIQUE (run_id, open_rule, close_rule)
);

CREATE INDEX IF NOT EXISTS idx_fno_bt_combination_run ON fno_bt_combination(run_id);

CREATE TABLE IF NOT EXISTS fno_bt_trade (
    id                  BIGSERIAL PRIMARY KEY,
    combination_id      BIGINT      NOT NULL REFERENCES fno_bt_combination(id) ON DELETE CASCADE,
    symbol              TEXT        NOT NULL,
    stock_name          TEXT,
    qualifying_date     DATE,
    open_date           DATE        NOT NULL,
    open_time           TIME,
    open_price          DOUBLE PRECISION NOT NULL,
    open_k              DOUBLE PRECISION,
    open_d              DOUBLE PRECISION,
    open_rule           TEXT,
    close_date          DATE,
    close_time          TIME,
    close_price         DOUBLE PRECISION,
    close_k             DOUBLE PRECISION,
    close_d             DOUBLE PRECISION,
    close_rule          TEXT,
    holding_bars        INTEGER,
    holding_days        INTEGER,
    quantity            INTEGER     NOT NULL DEFAULT 0,
    gross_pnl           DOUBLE PRECISION NOT NULL DEFAULT 0,
    charges             DOUBLE PRECISION NOT NULL DEFAULT 0,
    net_pnl             DOUBLE PRECISION NOT NULL DEFAULT 0,
    outcome             TEXT        CHECK (outcome IN ('WIN','LOSS','FLAT','OPEN'))
);

CREATE INDEX IF NOT EXISTS idx_fno_bt_trade_combination ON fno_bt_trade(combination_id);
