-- F&O Volume: Short Selling Strategy Backtesting (the owner's prototype, brought into the app).
--
-- Additive only. New tables, two new menu rows under F&O Volume. No existing table, screen, menu
-- row or address is changed: the earlier Backtesting study (V140, fno_bt_*) stays as it is.
-- Every row belongs to the signed-in login that made it. Candles are NOT copied: runs read
-- broker_market_candles at run time. Reversible: db/rollback/postgresql/V142__fno_short_selling_backtest_down.sql.

CREATE TABLE IF NOT EXISTS fno_sbt_config (
    id              BIGSERIAL PRIMARY KEY,
    owner_user_id   BIGINT      NOT NULL,
    name            TEXT        NOT NULL,
    cfg_json        TEXT        NOT NULL,
    created_at      TIMESTAMP   NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP   NOT NULL DEFAULT NOW(),
    CONSTRAINT fno_sbt_config_name_per_owner UNIQUE (owner_user_id, name)
);

-- The settings being edited, so leaving the screen does not lose them (the prototype kept this in the browser).
CREATE TABLE IF NOT EXISTS fno_sbt_draft (
    owner_user_id   BIGINT      PRIMARY KEY,
    config_id       BIGINT      REFERENCES fno_sbt_config(id) ON DELETE SET NULL,
    cfg_json        TEXT        NOT NULL,
    updated_at      TIMESTAMP   NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS fno_sbt_run (
    id              BIGSERIAL PRIMARY KEY,
    owner_user_id   BIGINT      NOT NULL,
    config_id       BIGINT      REFERENCES fno_sbt_config(id) ON DELETE SET NULL,
    name            TEXT        NOT NULL,
    cfg_json        TEXT        NOT NULL,
    status          TEXT        NOT NULL DEFAULT 'RUNNING'
                    CHECK (status IN ('RUNNING','DONE','STOPPED','FAILED')),
    progress        DOUBLE PRECISION NOT NULL DEFAULT 0,
    progress_text   TEXT,
    stop_requested  BOOLEAN     NOT NULL DEFAULT FALSE,
    message         TEXT,
    n_stocks        INTEGER     NOT NULL DEFAULT 0,
    -- Volume-screen report, stocks with no data, and per-timeframe range and split, as the engine returned them.
    result_json     TEXT,
    started_at      TIMESTAMP   NOT NULL DEFAULT NOW(),
    finished_at     TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_fno_sbt_run_owner ON fno_sbt_run(owner_user_id, started_at DESC);

-- One row per entry x exit x timeframe combination. Metrics are kept exactly as the engine produced
-- them (overall, in-sample, out-of-sample), with the headline figures as columns for sorting.
CREATE TABLE IF NOT EXISTS fno_sbt_result (
    id              BIGSERIAL PRIMARY KEY,
    run_id          BIGINT      NOT NULL REFERENCES fno_sbt_run(id) ON DELETE CASCADE,
    combo_key       TEXT        NOT NULL,
    timeframe_min   INTEGER     NOT NULL,
    entry_json      TEXT        NOT NULL,
    exit_json       TEXT        NOT NULL,
    score           DOUBLE PRECISION,
    robust          BOOLEAN     NOT NULL DEFAULT FALSE,
    few             BOOLEAN     NOT NULL DEFAULT FALSE,
    signals         INTEGER     NOT NULL DEFAULT 0,
    skip_json       TEXT,
    all_json        TEXT        NOT NULL,
    is_json         TEXT        NOT NULL,
    oos_json        TEXT        NOT NULL,
    trades          INTEGER     NOT NULL DEFAULT 0,
    net_profit      DOUBLE PRECISION NOT NULL DEFAULT 0,
    CONSTRAINT fno_sbt_result_combo UNIQUE (run_id, combo_key)
);
CREATE INDEX IF NOT EXISTS idx_fno_sbt_result_run ON fno_sbt_result(run_id);

-- Every trade, in the prototype's trade-report columns. Times are IST clock time.
CREATE TABLE IF NOT EXISTS fno_sbt_trade (
    id              BIGSERIAL PRIMARY KEY,
    result_id       BIGINT      NOT NULL REFERENCES fno_sbt_result(id) ON DELETE CASCADE,
    symbol          TEXT        NOT NULL,
    stock_name      TEXT,
    trading_date    DATE,
    entry_date      DATE        NOT NULL,
    entry_time      TEXT,
    entry_price     DOUBLE PRECISION NOT NULL,
    entry_k         DOUBLE PRECISION,
    entry_d         DOUBLE PRECISION,
    entry_condition TEXT,
    exit_date       DATE,
    exit_time       TEXT,
    exit_price      DOUBLE PRECISION,
    exit_k          DOUBLE PRECISION,
    exit_d          DOUBLE PRECISION,
    exit_condition  TEXT,
    holding         TEXT,
    quantity        INTEGER     NOT NULL DEFAULT 0,
    gross_pnl       DOUBLE PRECISION NOT NULL DEFAULT 0,
    charges         DOUBLE PRECISION NOT NULL DEFAULT 0,
    net_pnl         DOUBLE PRECISION NOT NULL DEFAULT 0,
    status          TEXT,
    -- Entry and exit instants as the engine holds them (IST clock time in epoch milliseconds), for charts.
    entry_ts        BIGINT,
    exit_ts         BIGINT
);
CREATE INDEX IF NOT EXISTS idx_fno_sbt_trade_result ON fno_sbt_trade(result_id);

-- Menu: two children under F&O Volume. The first keeps the existing F&O Volume screen one click away,
-- because a menu row with children opens its list instead of navigating.
INSERT INTO acl_menu_items (menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order) VALUES
    ('fno_volume_screen',  'fno_signals', 'Derivatives (F&O)', 'F&O Volume',                         '/futures-options',                         NULL, 'fno_signals.view', TRUE, 401),
    ('fno_short_backtest', 'fno_signals', 'Derivatives (F&O)', 'Short Selling Strategy Backtesting', '/futures-options/short-selling-backtest',  NULL, 'fno_signals.view', TRUE, 402)
ON CONFLICT (menu_key) DO NOTHING;
