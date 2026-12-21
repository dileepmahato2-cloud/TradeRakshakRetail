-- Phase 3C: Attention Alerts. Rules the Super Admin sets; a pop-up every login sees.
--
-- Three rules, all on a TRADING-day basis (weekends and NSE holidays skipped, from market_holidays
-- through MarketCalendarService - no second calendar):
--
--   WEEKLY_RETURN          close(today) / close(5 trading days ago) - 1  >  threshold_pct
--   RETURN_TARGET_MISSED   the 22-trading-day return is BELOW target_pct
--   CONSECUTIVE_LOSSES     loss_count closed trades in a row, or that many down closes in a row
--
-- Rules combine with OR: any one of them flags the stock.
--
-- Why a table and not app_config: the brief asks for versioning, who changed what and when, and
-- rollback. app_config holds one value per key with no history, so settings changes there cannot be
-- rolled back or attributed. attention_alert_rule holds the live row; every save first copies the
-- row it replaces into attention_alert_rule_version, so the history is the audit trail.
--
-- Users never read these rows. Following Phase 3B, a reader is served results only - symbol, rule,
-- value, severity, date - and the thresholds behind them are the platform's own logic. Whether the
-- threshold appears in the pop-up's wording is the Super Admin's choice and is OFF by default.
--
-- Additive: three new tables, nothing altered or dropped. Seeded with the brief's defaults and
-- enabled, because a rule that ships disabled is a feature nobody ever sees.
--
-- Reversible: db/rollback/postgresql/V137__attention_alerts_down.sql.

CREATE TABLE IF NOT EXISTS attention_alert_rule (
    rule_key        TEXT PRIMARY KEY,
    enabled         BOOLEAN     NOT NULL DEFAULT TRUE,
    severity        TEXT        NOT NULL DEFAULT 'WARNING',   -- INFO | WARNING | CRITICAL
    threshold_pct   NUMERIC(10,4),                            -- rules 1 and 2
    period_days     INTEGER,                                  -- trading days in the look-back
    loss_count      INTEGER,                                  -- rule 3
    basis           TEXT        NOT NULL DEFAULT 'TRADES',    -- rule 3: TRADES | CLOSES
    scope           TEXT        NOT NULL DEFAULT 'HOLDINGS',  -- HOLDINGS | WATCHLIST | ALL_NSE | LIST
    scope_list      TEXT,                                     -- comma-separated symbols when scope = LIST
    audience_roles  TEXT        NOT NULL DEFAULT '*',         -- '*' = every role, else comma-separated codes
    message         TEXT        NOT NULL,
    show_threshold  BOOLEAN     NOT NULL DEFAULT FALSE,       -- put the figure's threshold in the wording
    run_eod         BOOLEAN     NOT NULL DEFAULT TRUE,
    run_hourly      BOOLEAN     NOT NULL DEFAULT FALSE,
    version         INTEGER     NOT NULL DEFAULT 1,
    updated_by      BIGINT,
    updated_at      TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- Every version this rule has had. Written before the live row is replaced, so row N is what the
-- rule looked like before save N+1 - which is what a rollback reads.
CREATE TABLE IF NOT EXISTS attention_alert_rule_version (
    id              BIGSERIAL PRIMARY KEY,
    rule_key        TEXT        NOT NULL,
    version         INTEGER     NOT NULL,
    settings_json   TEXT        NOT NULL,
    changed_by      BIGINT,
    changed_at      TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (rule_key, version)
);

-- What the evaluation found. The pop-up reads only this, so a login never waits for a calculation.
CREATE TABLE IF NOT EXISTS attention_alert_result (
    id              BIGSERIAL PRIMARY KEY,
    user_id         BIGINT      NOT NULL,
    symbol          TEXT        NOT NULL,
    rule_key        TEXT        NOT NULL,
    rule_version    INTEGER     NOT NULL,
    value_num       NUMERIC(14,4),
    value_text      TEXT        NOT NULL,
    session_date    DATE        NOT NULL,
    severity        TEXT        NOT NULL,
    -- CLEAN: no corporate action fell inside the window, so the stored closes already are the
    -- adjusted ones. ACTION_IN_WINDOW: one did, and this figure spans it - said plainly rather
    -- than quietly reporting a return a split has made meaningless.
    basis           TEXT        NOT NULL DEFAULT 'CLEAN',
    acknowledged_at TIMESTAMP,
    snoozed_until   TIMESTAMP,
    created_at      TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (user_id, symbol, rule_key, session_date)
);

CREATE INDEX IF NOT EXISTS idx_attention_result_user_open
    ON attention_alert_result (user_id, session_date DESC)
    WHERE acknowledged_at IS NULL;

INSERT INTO attention_alert_rule
    (rule_key, severity, threshold_pct, period_days, loss_count, basis, scope, message)
VALUES
    ('WEEKLY_RETURN',        'INFO',     2.00, 5,  NULL, 'TRADES', 'HOLDINGS',
     'Moved more than expected over the last week.'),
    ('RETURN_TARGET_MISSED', 'WARNING', 15.00, 22, NULL, 'TRADES', 'HOLDINGS',
     'Has not reached the return you were watching for over this period.'),
    ('CONSECUTIVE_LOSSES',   'CRITICAL', NULL, NULL,   4, 'TRADES', 'HOLDINGS',
     'Several closed trades in a row went against you in this stock.')
ON CONFLICT (rule_key) DO NOTHING;
