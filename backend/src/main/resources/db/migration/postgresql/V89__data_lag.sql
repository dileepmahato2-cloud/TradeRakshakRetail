-- Revamp step 2a: the SEBI 30-day lag (circular of 8 May 2026, effective 1 July 2026).
--
-- Two scopes, decided on the server from the account (DataLagService):
--   INSTITUTE  any login with an institute: prices end at least 30 days before today
--   PLATFORM   retail, super admin, staff, jobs, Data Hub: live (lag 0)
--
-- The two values live in application_settings with is_editable = 0, so the generic System
-- Settings screen, bulk update and import cannot change them. Only PUT /api/settings/data-lag
-- writes them, and it refuses an institute value below 30. DataLagService also reads the
-- institute value as at least 30, whatever the row says.

INSERT INTO application_settings (category, setting_key, setting_name, setting_value, data_type, default_value,
                                  min_value, max_value, description, is_editable, is_active, display_order, created_at)
VALUES
    ('DATA_LAG', 'data.lag_days.institute', 'Price lag for institute users (days)', '30', 'INTEGER', '30', '30', '365',
     'SEBI circular of 8 May 2026: price data for educational use must be at least 30 days old. Never below 30. '
     || 'Changed only on the data-lag endpoint (Super Admin, audited).', 0, 1, 1, to_char(now() AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM-DD HH24:MI:SS')),
    ('DATA_LAG', 'data.lag_days.platform', 'Price lag for platform users (days)', '0', 'INTEGER', '0', '0', '365',
     '0 = live. Retail, Super Admin, staff, back-end jobs and the Data Hub. '
     || 'Changed only on the data-lag endpoint (Super Admin, audited).', 0, 1, 2, to_char(now() AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM-DD HH24:MI:SS'))
ON CONFLICT (setting_key) DO NOTHING;

-- Every institute-scope read of market data: who, which institute, which screen, which cut-off.
-- Append-only; exported by the Super Admin for the exchange audit trail.
CREATE TABLE IF NOT EXISTS data_use_log (
    id             BIGSERIAL PRIMARY KEY,
    user_id        BIGINT      NOT NULL,
    institution_id BIGINT,
    role_code      TEXT,
    screen         TEXT        NOT NULL,
    lag_days       INTEGER     NOT NULL,
    cut_off        DATE        NOT NULL,
    read_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS ix_data_use_log_read_at ON data_use_log (read_at);
CREATE INDEX IF NOT EXISTS ix_data_use_log_institute ON data_use_log (institution_id, read_at);

-- Administrator-only permissions. Changing a value is also limited to a Super Admin in code.
-- No menu item yet: there is no screen for these (the values show read-only on System Settings).
INSERT INTO acl_permissions (code, module, module_label, function, admin_only, sort_order) VALUES
    ('data_lag.view',   'data_lag', 'Data lag (SEBI 30 days)', 'view',   TRUE, 258),
    ('data_lag.edit',   'data_lag', 'Data lag (SEBI 30 days)', 'edit',   TRUE, 259),
    ('data_lag.export', 'data_lag', 'Data lag (SEBI 30 days)', 'export', TRUE, 260)
ON CONFLICT (code) DO NOTHING;
INSERT INTO acl_role_permissions (role_code, permission_code) VALUES
    ('ADMIN', 'data_lag.view'), ('ADMIN', 'data_lag.export')
ON CONFLICT DO NOTHING;
