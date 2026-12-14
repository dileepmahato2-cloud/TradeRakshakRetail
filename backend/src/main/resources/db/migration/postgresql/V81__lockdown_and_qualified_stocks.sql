-- 1. Passwords typed while creating users were copied into the audit table. Remove the values;
--    the rest of each audit row stays.
UPDATE user_management_audit
SET details_json = regexp_replace(details_json,
        '"([A-Za-z_]*password)"\s*:\s*"(\\.|[^"\\])*"', '"\1":"(removed)"', 'gi')
WHERE details_json ~* 'password"\s*:\s*"';

-- 2. Who may create their own login. Off until the owner opens it.
INSERT INTO application_settings
    (category, setting_key, setting_name, setting_value, data_type, default_value, description,
     is_editable, is_active, display_order, config_version, created_at)
SELECT 'USER_ACCESS', 'auth.self_registration', 'Open self-registration', 'false', 'BOOLEAN', 'false',
       'On: anyone who can open the site may create a free-trial login. Off: only an administrator creates logins.',
       1, 1, 5, 1, to_char(now(), 'YYYY-MM-DD"T"HH24:MI:SS')
WHERE NOT EXISTS (SELECT 1 FROM application_settings WHERE setting_key = 'auth.self_registration');

-- 3. Qualified Stocks: what each list held at 3:15 PM, kept for good.
CREATE TABLE IF NOT EXISTS qualified_lists (
    id             BIGINT PRIMARY KEY,
    list_key       TEXT NOT NULL UNIQUE,
    internal_name  TEXT NOT NULL,               -- shown to administrators
    public_name    TEXT NOT NULL,               -- shown to everyone else: says nothing about the rule
    non_admin_view BOOLEAN NOT NULL DEFAULT TRUE,
    display_order  INTEGER NOT NULL DEFAULT 0
);
INSERT INTO qualified_lists (id, list_key, internal_name, public_name, non_admin_view, display_order) VALUES
    (1, 'RSI45_STOCH',     'RSI 45 - Stochastic',    'Swing List 1', TRUE,  1),
    (2, 'RSI45_VOLUME',    'RSI 45 - Volume',        'Swing List 2', TRUE,  2),
    (3, 'ELIGIBLE_0_5',    'Eligible Stocks 0-5%',   'Swing List 3', TRUE,  3),
    (4, 'FNO_VOLUME_SELL', 'F&O Volume Sell',        'F&O List',     FALSE, 4)
ON CONFLICT DO NOTHING;

-- One row per list per trading day. This is what tells "nothing qualified" from "the scan did not run".
CREATE TABLE IF NOT EXISTS qualified_runs (
    run_date        DATE NOT NULL,
    list_id         BIGINT NOT NULL REFERENCES qualified_lists(id),
    status          TEXT NOT NULL CHECK (status IN ('DONE', 'LATE', 'FAILED')),
    recorded_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    stored_count    INTEGER NOT NULL DEFAULT 0,
    qualified_total INTEGER,                    -- before the list was cut to its size; administrators only
    note            TEXT,
    PRIMARY KEY (run_date, list_id)
);

CREATE TABLE IF NOT EXISTS qualified_stocks (
    id             BIGSERIAL PRIMARY KEY,
    qualified_date DATE NOT NULL,
    qualified_at   TIMESTAMPTZ NOT NULL,
    symbol         TEXT NOT NULL,
    stock_name     TEXT,
    exchange       TEXT NOT NULL DEFAULT 'NSE',
    sector         TEXT,
    source_type    TEXT NOT NULL CHECK (source_type IN ('SYSTEM', 'USER_LOGIC')),
    logic_id       BIGINT NOT NULL,             -- SYSTEM: qualified_lists.id; USER_LOGIC: the saved strategy
    owner_user_id  BIGINT,                      -- empty for SYSTEM
    institution_id BIGINT,
    rank_no        INTEGER,
    price          DOUBLE PRECISION,
    prev_close     DOUBLE PRECISION,
    change_pct     DOUBLE PRECISION,
    volume         DOUBLE PRECISION,
    signal_label   TEXT,
    admin_detail   JSONB,                       -- the figures behind the rule; never sent to non-administrators
    origin         TEXT NOT NULL CHECK (origin IN ('LIVE', 'LATE', 'BACKFILL')),
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK ((source_type = 'SYSTEM') = (owner_user_id IS NULL))
);
-- COALESCE: PostgreSQL treats two empty owners as different, which would allow duplicates.
CREATE UNIQUE INDEX IF NOT EXISTS ux_qualified_stocks
    ON qualified_stocks (qualified_date, symbol, source_type, logic_id, COALESCE(owner_user_id, 0));
CREATE INDEX IF NOT EXISTS ix_qualified_stocks_date   ON qualified_stocks (qualified_date DESC, symbol);
CREATE INDEX IF NOT EXISTS ix_qualified_stocks_owner  ON qualified_stocks (owner_user_id, qualified_date DESC);
CREATE INDEX IF NOT EXISTS ix_qualified_stocks_symbol ON qualified_stocks (symbol, qualified_date DESC);

-- A stored day never changes, whatever code runs later.
CREATE OR REPLACE FUNCTION qualified_stocks_insert_only() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'qualified_stocks is a permanent record: % is not allowed', TG_OP;
END $$;
DROP TRIGGER IF EXISTS trg_qualified_stocks_insert_only ON qualified_stocks;
CREATE TRIGGER trg_qualified_stocks_insert_only BEFORE UPDATE OR DELETE ON qualified_stocks
    FOR EACH ROW EXECUTE FUNCTION qualified_stocks_insert_only();

-- A run marked FAILED may still succeed later that day, or the next morning. A finished one is final.
CREATE OR REPLACE FUNCTION qualified_runs_final() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' OR OLD.status <> 'FAILED' THEN
        RAISE EXCEPTION 'qualified_runs: a finished run cannot be changed (% of % / list %)', TG_OP, OLD.run_date, OLD.list_id;
    END IF;
    RETURN NEW;
END $$;
DROP TRIGGER IF EXISTS trg_qualified_runs_final ON qualified_runs;
CREATE TRIGGER trg_qualified_runs_final BEFORE UPDATE OR DELETE ON qualified_runs
    FOR EACH ROW EXECUTE FUNCTION qualified_runs_final();
