-- Qualified Stocks: the user's own uploaded stock list, a no-code strategy run on it, and a Telegram
-- alert per strategy. The 3:15 PM lists already on the screen are untouched.
--
-- Every record has an owner (owner_id) and the owner's institute at the time (institute_id; NULL for
-- a retail or platform login). Who may see whose records is decided on the server (QswScope) from the
-- live tables, so a student taken out of a facilitator's group is out of sight at once.
-- Undo: db/rollback/postgresql/V113__qualified_stocks_workbench_down.sql.

CREATE TABLE IF NOT EXISTS qsw_upload (
    id            BIGSERIAL PRIMARY KEY,
    owner_id      BIGINT      NOT NULL REFERENCES users(id),
    institute_id  BIGINT      REFERENCES institutions(id),
    file_name     VARCHAR(200) NOT NULL,
    file_size     BIGINT      NOT NULL,
    columns       JSONB       NOT NULL,          -- [{"name": "...", "type": "number" | "text"}], in file order
    rows_read     INT         NOT NULL,
    rows_saved    INT         NOT NULL,
    rows_skipped  INT         NOT NULL,
    uploaded_by   BIGINT      NOT NULL REFERENCES users(id),
    uploaded_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at    TIMESTAMPTZ
);
CREATE INDEX IF NOT EXISTS idx_qsw_upload_owner ON qsw_upload (owner_id, uploaded_at DESC) WHERE deleted_at IS NULL;
CREATE INDEX IF NOT EXISTS idx_qsw_upload_inst ON qsw_upload (institute_id, uploaded_at DESC) WHERE deleted_at IS NULL;

-- One row of an uploaded file. The columns differ per file, so the values are one JSON object.
CREATE TABLE IF NOT EXISTS qsw_row (
    upload_id  BIGINT NOT NULL REFERENCES qsw_upload(id) ON DELETE CASCADE,
    row_no     INT    NOT NULL,                  -- the row number in the file (header = 1)
    data       JSONB  NOT NULL,
    PRIMARY KEY (upload_id, row_no)
);

CREATE TABLE IF NOT EXISTS qsw_strategy (
    id               BIGSERIAL PRIMARY KEY,
    owner_id         BIGINT      NOT NULL REFERENCES users(id),
    institute_id     BIGINT      REFERENCES institutions(id),
    name             VARCHAR(80) NOT NULL,
    base_filter      JSONB       NOT NULL,       -- a rule group, applied first
    rules            JSONB       NOT NULL,       -- a rule group, applied to what passed the base filter
    telegram_on      BOOLEAN     NOT NULL DEFAULT FALSE,
    post_when_empty  BOOLEAN     NOT NULL DEFAULT FALSE,
    created_by       BIGINT      NOT NULL REFERENCES users(id),
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_by       BIGINT      REFERENCES users(id),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at       TIMESTAMPTZ
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_qsw_strategy_name ON qsw_strategy (owner_id, lower(name)) WHERE deleted_at IS NULL;
CREATE INDEX IF NOT EXISTS idx_qsw_strategy_inst ON qsw_strategy (institute_id) WHERE deleted_at IS NULL;

CREATE TABLE IF NOT EXISTS qsw_run (
    id            BIGSERIAL PRIMARY KEY,
    strategy_id   BIGINT      NOT NULL REFERENCES qsw_strategy(id),
    owner_id      BIGINT      NOT NULL REFERENCES users(id),
    institute_id  BIGINT      REFERENCES institutions(id),
    upload_id     BIGINT      NOT NULL REFERENCES qsw_upload(id),
    run_by        BIGINT      NOT NULL REFERENCES users(id),
    run_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    total         INT         NOT NULL,
    after_base    INT         NOT NULL,
    qualified     INT         NOT NULL,
    results       JSONB       NOT NULL,          -- [{"row": n, "matched": ["RSI is less than 45", ...]}]
    telegram      VARCHAR(400)                   -- what happened to the alert, in words
);
CREATE INDEX IF NOT EXISTS idx_qsw_run_strategy ON qsw_run (strategy_id, run_at DESC);

-- Telegram: posts stay rows of the outbox (notification_delivery_log, channel TELEGRAM). A strategy
-- alert is posted to the owner's institute channel, or the platform channel for a retail login; the
-- row says which, so a retry goes to the same place and the post history can be scoped.
ALTER TABLE notification_delivery_log ADD COLUMN IF NOT EXISTS institute_id BIGINT;
ALTER TABLE notification_delivery_log ADD COLUMN IF NOT EXISTS telegram_target VARCHAR(20);   -- PLATFORM | INSTITUTE; NULL = PLATFORM

-- Real posting is off until the Super Admin switches it on; until then every post is a demo post.
ALTER TABLE telegram_alert_settings ADD COLUMN IF NOT EXISTS live_on BOOLEAN NOT NULL DEFAULT FALSE;

-- One Telegram channel per institute, set by the Super Admin or that institute's admin. The token is
-- encrypted like the platform's and never returned.
CREATE TABLE IF NOT EXISTS telegram_institute_channel (
    institution_id  BIGINT PRIMARY KEY REFERENCES institutions(id),
    bot_token_enc   TEXT        NOT NULL,
    token_last4     VARCHAR(4)  NOT NULL,
    chat_id         VARCHAR(64) NOT NULL,
    channel_link    VARCHAR(200),
    updated_by      BIGINT      NOT NULL,
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Permissions. qualified_stocks.view and .export already exist. A permission's function must be one of
-- view/create/edit/delete/export/approve/assign, so each new one is its own module under Qualified Stocks.
INSERT INTO acl_permissions (code, module, module_label, function, admin_only, sort_order) VALUES
    ('qs_upload.create',  'qs_upload',   'Qualified Stocks: upload',           'create', FALSE, 31),
    ('qs_strategy.edit',  'qs_strategy', 'Qualified Stocks: create or edit strategy', 'edit', FALSE, 32),
    ('qs_run.create',     'qs_run',      'Qualified Stocks: run strategy',     'create', FALSE, 33),
    ('qs_alert.create',   'qs_alert',    'Qualified Stocks: send alert',       'create', FALSE, 34),
    ('qs_others.view',    'qs_others',   'Qualified Stocks: view others'' data', 'view',  FALSE, 35)
ON CONFLICT (code) DO NOTHING;

-- Every learner and subscriber role works on their own data. Facilitators and institute admins may
-- also look at others' (their students / their institute). Employees (STAFF, ADMIN) get nothing here:
-- the Super Admin grants it per login, and their institute list (acl_user_institutes) limits it.
-- Institutes with a ceiling keep it: these are not added to any ceiling.
INSERT INTO acl_role_permissions (role_code, permission_code)
SELECT r.role_code, p.code
  FROM (VALUES ('RETAIL'), ('DISTRIBUTOR'), ('STUDENT'), ('FACILITATOR'), ('INSTITUTE')) AS r(role_code)
 CROSS JOIN (VALUES ('qualified_stocks.view'), ('qualified_stocks.export'), ('qs_upload.create'),
                    ('qs_run.create'), ('qs_strategy.edit'), ('qs_alert.create')) AS p(code)
ON CONFLICT DO NOTHING;
INSERT INTO acl_role_permissions (role_code, permission_code) VALUES
    ('FACILITATOR', 'qs_others.view'), ('INSTITUTE', 'qs_others.view')
ON CONFLICT DO NOTHING;
