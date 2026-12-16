-- Phase 4 (design v5, section 8): one generic broker layer.
--   broker          the catalogue: which brokers exist and how they log in
--   broker_field    the connect form of each broker, drawn by the screen (no broker-specific screen code)
--   broker_connection  a login's connection to a broker: non-secret values, health, last test, static IP
--   secret_vault    secret values, one row per field, encrypted by the application (SecretCipher), write-only
--
-- Dhan: existing connections get a broker_connection row that points at their broker_credentials row
-- (legacy_credential_id). Their secrets stay where the Dhan adapter reads them and are NOT copied into the vault:
-- one place per secret. They move when the Dhan adapter reads the vault (listed as not done).

CREATE TABLE IF NOT EXISTS broker (
    code               TEXT PRIMARY KEY,
    name               TEXT NOT NULL,
    status             TEXT NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'CONNECT_ONLY', 'OFF')),
    login_flow         TEXT NOT NULL,
    token_lifetime     TEXT,
    static_ip_rule     TEXT,
    docs_url           TEXT,
    sort_order         INTEGER NOT NULL DEFAULT 100
);
COMMENT ON COLUMN broker.status IS 'ACTIVE: an adapter places reads and orders. CONNECT_ONLY: details can be saved and checked for completeness; no adapter yet. OFF: hidden.';

CREATE TABLE IF NOT EXISTS broker_field (
    broker_code        TEXT NOT NULL REFERENCES broker(code) ON DELETE CASCADE,
    field_key          TEXT NOT NULL,
    label              TEXT NOT NULL,
    kind               TEXT NOT NULL CHECK (kind IN ('TEXT', 'SECRET', 'URL')),
    required           BOOLEAN NOT NULL DEFAULT TRUE,
    entered            TEXT NOT NULL DEFAULT 'ONCE' CHECK (entered IN ('ONCE', 'DAILY')),
    help               TEXT,
    pattern            TEXT,
    sort_order         INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (broker_code, field_key)
);

CREATE TABLE IF NOT EXISTS broker_connection (
    id                    BIGSERIAL PRIMARY KEY,
    user_id               BIGINT NOT NULL,
    institution_id        BIGINT,
    broker_code           TEXT NOT NULL REFERENCES broker(code),
    label                 TEXT,
    field_values          JSONB NOT NULL DEFAULT '{}'::jsonb,
    status                TEXT NOT NULL DEFAULT 'NOT_TESTED'
                          CHECK (status IN ('NOT_TESTED', 'OK', 'FAILED', 'EXPIRED', 'INCOMPLETE', 'PAUSED')),
    last_test_at          TIMESTAMP,
    last_test_message     TEXT,
    token_expires_at      TIMESTAMP,
    static_ip             TEXT,
    legacy_credential_id  BIGINT UNIQUE,
    created_at            TIMESTAMP NOT NULL DEFAULT now(),
    updated_at            TIMESTAMP NOT NULL DEFAULT now(),
    deleted_at            TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_broker_connection_user ON broker_connection (user_id) WHERE deleted_at IS NULL;
COMMENT ON COLUMN broker_connection.field_values IS 'Non-secret fields only (kind TEXT or URL). Secrets live in secret_vault.';

CREATE TABLE IF NOT EXISTS secret_vault (
    id               BIGSERIAL PRIMARY KEY,
    connection_id    BIGINT NOT NULL REFERENCES broker_connection(id) ON DELETE CASCADE,
    field_key        TEXT NOT NULL,
    ciphertext       TEXT NOT NULL,
    updated_at       TIMESTAMP NOT NULL DEFAULT now(),
    updated_by       BIGINT,
    UNIQUE (connection_id, field_key)
);
COMMENT ON TABLE secret_vault IS 'Write-only: no API returns ciphertext or plain text; screens see only that a value is stored and when it changed.';

-- ── Catalogue ───────────────────────────────────────────────────────────────────────────────────────────
-- Fields confirmed from each broker's developer documentation on 16 Dec 2026:
--   Dhan      existing adapter (client id, access token, PIN, TOTP secret)
--   Angel One SmartAPI SDK README: api_key, client code, PIN, TOTP from the QR value; generateSession
--   Fyers     API v3 docs: client_id (App ID), secret_key, redirect_uri; auth code then validate-authcode;
--             access tokens expire daily at 6:30 AM
--   Groww     Trade API SDK docs: API key + secret (daily approval) or TOTP token + TOTP secret (no expiry)
INSERT INTO broker (code, name, status, login_flow, token_lifetime, static_ip_rule, docs_url, sort_order) VALUES
    ('DHAN',      'Dhan',      'ACTIVE',       'Access token from the Dhan web console, or generated from PIN and TOTP', 'About 24 hours', 'Register the static IP with Dhan before order APIs are used (exchange rule for API orders).', 'https://dhanhq.co/docs/v2/', 10),
    ('ANGEL_ONE', 'Angel One', 'CONNECT_ONLY', 'generateSession with client code, PIN and a TOTP code; returns a JWT and a refresh token', 'Not stated in the SDK documentation', 'Not confirmed from Angel One''s documentation; enter the static IP you registered with them.', 'https://smartapi.angelbroking.com/docs', 20),
    ('FYERS',     'Fyers',     'CONNECT_ONLY', 'Browser login returns an auth code; validate-authcode with SHA-256(app id:secret) returns the access token', 'Until 6:30 AM the next day', 'Not stated on the authentication pages.', 'https://fyers.in/api-docs/v3/', 30),
    ('GROWW',     'Groww',     'CONNECT_ONLY', 'get_access_token with an API key and secret (approved daily), or a TOTP token and TOTP code', 'TOTP flow: no expiry; key-and-secret flow: daily approval', 'Not stated in the SDK documentation.', 'https://groww.in/trade-api/docs', 40)
ON CONFLICT (code) DO NOTHING;

INSERT INTO broker_field (broker_code, field_key, label, kind, required, entered, help, pattern, sort_order) VALUES
    ('DHAN', 'client_id',    'Dhan client ID',       'TEXT',   TRUE,  'ONCE',  'The number shown on your Dhan profile.', '^[0-9]{6,12}$', 1),
    ('DHAN', 'access_token', 'Access token',         'SECRET', FALSE, 'DAILY', 'From web.dhan.co → Profile → DhanHQ Trading APIs. Lasts about a day.', NULL, 2),
    ('DHAN', 'pin',          'Dhan PIN',             'SECRET', FALSE, 'ONCE',  'Used with the TOTP secret to make a new token each day.', '^[0-9]{4,6}$', 3),
    ('DHAN', 'totp_secret',  'TOTP secret',          'SECRET', FALSE, 'ONCE',  'The setup key shown when you turned on TOTP at Dhan.', NULL, 4),

    ('ANGEL_ONE', 'api_key',     'API key',            'SECRET', TRUE, 'ONCE', 'From the SmartAPI developer portal (your app).', NULL, 1),
    ('ANGEL_ONE', 'client_code', 'Client code',        'TEXT',   TRUE, 'ONCE', 'Your Angel One client ID.', '^[A-Za-z0-9]{3,20}$', 2),
    ('ANGEL_ONE', 'pin',         'PIN',                'SECRET', TRUE, 'ONCE', 'Your Angel One login PIN.', '^[0-9]{4,6}$', 3),
    ('ANGEL_ONE', 'totp_secret', 'TOTP secret (QR value)', 'SECRET', TRUE, 'ONCE', 'The value behind the QR code when you enabled TOTP for SmartAPI.', NULL, 4),

    ('FYERS', 'client_id',    'App ID (client_id)',  'TEXT',   TRUE, 'ONCE', 'Shown after you create the app, e.g. XXXX-100.', '^[A-Za-z0-9]+-[0-9]+$', 1),
    ('FYERS', 'secret_key',   'Secret key',          'SECRET', TRUE, 'ONCE', 'The app secret. Fyers asks that it is never shared.', NULL, 2),
    ('FYERS', 'redirect_uri', 'Redirect URL',        'URL',    TRUE, 'ONCE', 'Must match the redirect URL saved in the Fyers app exactly.', '^https://', 3),
    ('FYERS', 'fyers_id',     'Fyers client ID',     'TEXT',   FALSE, 'ONCE', 'Your trading account ID, for display.', NULL, 4),

    ('GROWW', 'api_key',     'API key or TOTP token', 'SECRET', TRUE,  'ONCE', 'From Groww Cloud → API keys. For the TOTP flow, the TOTP token.', NULL, 1),
    ('GROWW', 'api_secret',  'API secret',            'SECRET', FALSE, 'ONCE', 'Key-and-secret flow only; Groww asks for approval each day.', NULL, 2),
    ('GROWW', 'totp_secret', 'TOTP secret',           'SECRET', FALSE, 'ONCE', 'TOTP flow only (no daily approval). Give either the API secret or this.', NULL, 3)
ON CONFLICT (broker_code, field_key) DO NOTHING;

-- ── Existing Dhan connections ───────────────────────────────────────────────────────────────────────────
INSERT INTO broker_connection (user_id, institution_id, broker_code, label, field_values, status, last_test_at,
                               last_test_message, token_expires_at, legacy_credential_id, created_at, updated_at)
SELECT c.user_id, c.institution_id, 'DHAN', COALESCE(NULLIF(c.broker_label, ''), 'Dhan'),
       CASE WHEN c.client_id IS NULL OR c.client_id = '' THEN '{}'::jsonb ELSE jsonb_build_object('client_id', c.client_id) END,
       CASE WHEN COALESCE(c.is_active, 1) = 0 THEN 'PAUSED'
            WHEN COALESCE(c.is_verified, 0) = 1 THEN 'OK'
            ELSE 'NOT_TESTED' END,
       CASE WHEN c.last_verified ~ '^\d{4}-\d{2}-\d{2}' THEN substring(c.last_verified FROM 1 FOR 19)::timestamp END,
       c.verification_msg,
       CASE WHEN c.token_expiry ~ '^\d{4}-\d{2}-\d{2}' THEN substring(replace(c.token_expiry, 'T', ' ') FROM 1 FOR 19)::timestamp END,
       c.id, now(), now()
FROM broker_credentials c
WHERE upper(COALESCE(c.broker_name, '')) LIKE 'DHAN%' AND c.user_id IS NOT NULL
ON CONFLICT (legacy_credential_id) DO NOTHING;

-- ── Market Data Hub permissions (the hub screens below) ─────────────────────────────────────────────────
INSERT INTO acl_permissions (code, module, module_label, function, admin_only, sort_order) VALUES
    ('data_hub.view',     'data_hub', 'Market Data Hub', 'view',    TRUE, 290),
    ('data_hub.create',   'data_hub', 'Market Data Hub', 'create',  TRUE, 291),
    ('data_hub.delete',   'data_hub', 'Market Data Hub', 'delete',  TRUE, 292),
    ('data_hub.approve',  'data_hub', 'Market Data Hub', 'approve', TRUE, 293),
    ('fii_dii.view',      'fii_dii',  'FII / DII flows', 'view',    FALSE, 296)
ON CONFLICT (code) DO NOTHING;

INSERT INTO acl_role_permissions (role_code, permission_code) VALUES
    ('ADMIN', 'data_hub.view'), ('ADMIN', 'data_hub.create'),
    ('ADMIN', 'fii_dii.view'), ('RETAIL', 'fii_dii.view'), ('STAFF', 'fii_dii.view')
ON CONFLICT DO NOTHING;

INSERT INTO acl_template_permissions (template_code, permission_code) VALUES
    ('DATA_OPERATOR', 'data_hub.view'), ('DATA_OPERATOR', 'data_hub.create'),
    ('DATA_ADMIN', 'data_hub.view'), ('DATA_ADMIN', 'data_hub.create'), ('DATA_ADMIN', 'data_hub.delete'), ('DATA_ADMIN', 'data_hub.approve')
ON CONFLICT DO NOTHING;

INSERT INTO acl_menu_items (menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order) VALUES
    ('broker_connections', NULL, 'Market Analytics', 'Broker Connections', '/broker/connections', 'M8 12h8M6 8a4 4 0 000 8M18 8a4 4 0 010 8', 'broker.view', FALSE, 81),
    ('data_hub',           NULL, 'Administration',   'Market Data Hub',    '/admin/data-hub',     'M4 6c0-1.7 3.6-3 8-3s8 1.3 8 3-3.6 3-8 3-8-1.3-8-3zM4 6v12c0 1.7 3.6 3 8 3s8-1.3 8-3V6M4 12c0 1.7 3.6 3 8 3s8-1.3 8-3', 'data_hub.view', TRUE, 158),
    ('fii_dii',            NULL, 'Market Analytics', 'FII / DII',          '/fii-dii',            'M4 19V9M10 19V5M16 19v-7M22 19H2', 'fii_dii.view', FALSE, 36)
ON CONFLICT (menu_key) DO NOTHING;

-- ── Market Data Hub tables ──────────────────────────────────────────────────────────────────────────────
-- An upload is staged, checked row by row, previewed, then committed in one transaction; a committed batch
-- can be rolled back because every row it wrote carries its batch id.
CREATE TABLE IF NOT EXISTS data_upload_batch (
    id              BIGSERIAL PRIMARY KEY,
    template        TEXT NOT NULL,
    file_name       TEXT,
    status          TEXT NOT NULL CHECK (status IN ('STAGED', 'COMMITTED', 'ROLLED_BACK', 'DISCARDED')),
    rows_total      INTEGER NOT NULL DEFAULT 0,
    rows_ok         INTEGER NOT NULL DEFAULT 0,
    rows_bad        INTEGER NOT NULL DEFAULT 0,
    header_note     TEXT,
    created_by      BIGINT,
    created_at      TIMESTAMP NOT NULL DEFAULT now(),
    committed_by    BIGINT,
    committed_at    TIMESTAMP,
    rolled_back_by  BIGINT,
    rolled_back_at  TIMESTAMP
);

-- Rows that failed a check (on upload or in a cleanup) wait here instead of being dropped or written.
CREATE TABLE IF NOT EXISTS data_quarantine (
    id            BIGSERIAL PRIMARY KEY,
    batch_id      BIGINT REFERENCES data_upload_batch(id) ON DELETE CASCADE,
    template      TEXT NOT NULL,
    row_number    INTEGER,
    raw           JSONB NOT NULL,
    problem       TEXT NOT NULL,
    status        TEXT NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'RELEASED', 'DISCARDED')),
    created_at    TIMESTAMP NOT NULL DEFAULT now(),
    resolved_by   BIGINT,
    resolved_at   TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_data_quarantine_open ON data_quarantine (template) WHERE status = 'OPEN';

-- Checked rows of a staged upload, with what each key held before the commit so the batch can be rolled back.
-- FII / DII rows commit into the existing institutional_activity table (no second copy of the figures).
CREATE TABLE IF NOT EXISTS data_upload_row (
    id           BIGSERIAL PRIMARY KEY,
    batch_id     BIGINT NOT NULL REFERENCES data_upload_batch(id) ON DELETE CASCADE,
    row_number   INTEGER NOT NULL,
    data         JSONB NOT NULL,
    action       TEXT,
    previous     JSONB
);
CREATE INDEX IF NOT EXISTS idx_data_upload_row_batch ON data_upload_row (batch_id);

-- Destructive Data Hub work (delete a range, restore, archive-and-clear) needs a second person's approval.
CREATE TABLE IF NOT EXISTS data_hub_request (
    id             BIGSERIAL PRIMARY KEY,
    action         TEXT NOT NULL CHECK (action IN ('CLEANUP', 'RESTORE', 'ARCHIVE_CLEAR')),
    target         TEXT NOT NULL,
    params         JSONB NOT NULL DEFAULT '{}'::jsonb,
    preview        JSONB,
    reason         TEXT NOT NULL,
    status         TEXT NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'DONE', 'FAILED', 'CANCELLED')),
    requested_by   BIGINT NOT NULL,
    requested_at   TIMESTAMP NOT NULL DEFAULT now(),
    decided_by     BIGINT,
    decided_at     TIMESTAMP,
    decision_note  TEXT,
    result         TEXT,
    CHECK (decided_by IS NULL OR decided_by <> requested_by)
);
