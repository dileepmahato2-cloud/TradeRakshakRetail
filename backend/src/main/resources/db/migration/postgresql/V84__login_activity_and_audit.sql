-- Phase 2 of ACCESS-CONTROL-AND-QUALIFIED-STOCKS-PLAN.md: sign-in names, forced password change,
-- sessions the server can end, login history and the audit log.
-- Only adds. Email sign-in keeps working, and logins that are open now stay open.

-- 1. users ---------------------------------------------------------------------------------------
ALTER TABLE users ADD COLUMN IF NOT EXISTS username             TEXT;
ALTER TABLE users ADD COLUMN IF NOT EXISTS must_change_password BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE users ADD COLUMN IF NOT EXISTS password_changed_at  TIMESTAMPTZ;
ALTER TABLE users ADD COLUMN IF NOT EXISTS token_version        INTEGER NOT NULL DEFAULT 0;
ALTER TABLE users ADD COLUMN IF NOT EXISTS last_active_at       TIMESTAMPTZ;

-- The part of the email before the @; with a number added when someone already has it.
CREATE OR REPLACE FUNCTION free_username(wanted TEXT) RETURNS TEXT LANGUAGE plpgsql AS $$
DECLARE
    base TEXT := trim(BOTH '._-' FROM regexp_replace(lower(split_part(COALESCE(wanted, ''), '@', 1)), '[^a-z0-9._-]+', '', 'g'));
    pick TEXT;
    n    INTEGER := 1;
BEGIN
    IF length(base) < 3 THEN base := 'user' || base; END IF;
    base := left(base, 40);
    pick := base;
    -- Two accounts created at the same moment must not be given the same name.
    PERFORM pg_advisory_xact_lock(hashtext('free_username'));
    WHILE EXISTS (SELECT 1 FROM users WHERE lower(username) = pick) LOOP
        n := n + 1;
        pick := base || n;
    END LOOP;
    RETURN pick;
END $$;

DO $$
DECLARE r RECORD;
BEGIN
    FOR r IN SELECT id, email FROM users WHERE username IS NULL OR trim(username) = '' ORDER BY id LOOP
        UPDATE users SET username = free_username(r.email) WHERE id = r.id;
    END LOOP;
END $$;

CREATE UNIQUE INDEX IF NOT EXISTS ux_users_username ON users (lower(username));
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_users_username') THEN
        -- Never an @: a sign-in name can then not be mistaken for somebody's email.
        ALTER TABLE users ADD CONSTRAINT ck_users_username CHECK (username ~ '^[A-Za-z0-9._-]{3,60}$');
    END IF;
END $$;

-- Passwords and status are changed from several screens. The database notices every one of them, so
-- a reset or a switched-off login always ends the sessions that were open.
CREATE OR REPLACE FUNCTION users_sign_in_rules() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.username IS NULL OR trim(NEW.username) = '' THEN
        NEW.username := CASE WHEN TG_OP = 'UPDATE' AND OLD.username IS NOT NULL THEN OLD.username ELSE free_username(NEW.email) END;
    END IF;
    IF TG_OP = 'UPDATE' THEN
        IF NEW.password IS DISTINCT FROM OLD.password THEN
            NEW.password_changed_at := now();
            NEW.token_version := OLD.token_version + 1;
        ELSIF lower(COALESCE(OLD.status, '')) = 'active' AND lower(COALESCE(NEW.status, '')) <> 'active' THEN
            NEW.token_version := OLD.token_version + 1;
        END IF;
    END IF;
    RETURN NEW;
END $$;
DROP TRIGGER IF EXISTS trg_users_sign_in_rules ON users;
CREATE TRIGGER trg_users_sign_in_rules BEFORE INSERT OR UPDATE ON users FOR EACH ROW EXECUTE FUNCTION users_sign_in_rules();

-- 2. Every attempt to sign in, and how long each session was used --------------------------------
CREATE TABLE IF NOT EXISTS login_activity (
    id             BIGSERIAL PRIMARY KEY,
    user_id        BIGINT,                        -- empty when no account has that name
    login_name     TEXT NOT NULL,                 -- as typed
    login_type     TEXT,                          -- the card chosen on the sign-in page
    success        BOOLEAN NOT NULL,
    reason         TEXT,                          -- why it was refused, for administrators only
    ip             TEXT,
    device         TEXT,
    token_version  INTEGER,                       -- of the account at that moment: a later reset ends the session
    login_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_active_at TIMESTAMPTZ,
    logout_at      TIMESTAMPTZ
);
CREATE INDEX IF NOT EXISTS ix_login_activity_at   ON login_activity (login_at DESC);
CREATE INDEX IF NOT EXISTS ix_login_activity_user ON login_activity (user_id, login_at DESC);

-- 3. What administrators and institutes did ------------------------------------------------------
CREATE TABLE IF NOT EXISTS audit_log (
    id             BIGSERIAL PRIMARY KEY,
    at             TIMESTAMPTZ NOT NULL DEFAULT now(),
    actor_id       BIGINT,
    actor_name     TEXT,                          -- as it was then, also when the account is renamed later
    actor_role     TEXT,
    action         TEXT NOT NULL,
    target_type    TEXT,
    target_id      BIGINT,
    target_name    TEXT,
    institution_id BIGINT,
    detail         JSONB,
    ip             TEXT
);
CREATE INDEX IF NOT EXISTS ix_audit_log_at     ON audit_log (at DESC);
CREATE INDEX IF NOT EXISTS ix_audit_log_target ON audit_log (target_type, target_id, at DESC);

-- One place from now on: what user_management_audit holds moves in, and nothing is written there any more.
CREATE OR REPLACE FUNCTION as_jsonb_or_text(v TEXT) RETURNS JSONB LANGUAGE plpgsql IMMUTABLE AS $$
BEGIN
    RETURN v::jsonb;
EXCEPTION WHEN OTHERS THEN
    RETURN to_jsonb(v);
END $$;
INSERT INTO audit_log (at, actor_id, actor_name, actor_role, action, target_type, target_id, target_name, institution_id, detail)
SELECT CASE WHEN m.created_at ~ '^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d'
            THEN left(m.created_at, 19)::timestamp AT TIME ZONE 'Asia/Kolkata' ELSE now() END,
       m.actor_user_id, a.name, a.role_code, m.activity_type, CASE WHEN m.target_user_id IS NULL THEN NULL ELSE 'USER' END,
       m.target_user_id, t.name, m.institution_id, as_jsonb_or_text(m.details_json)
FROM user_management_audit m
LEFT JOIN users a ON a.id = m.actor_user_id
LEFT JOIN users t ON t.id = m.target_user_id
WHERE NOT EXISTS (SELECT 1 FROM audit_log)
ORDER BY m.id;

CREATE OR REPLACE FUNCTION audit_log_is_final() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'The audit log cannot be changed or deleted.';
END $$;
DROP TRIGGER IF EXISTS trg_audit_log_is_final ON audit_log;
CREATE TRIGGER trg_audit_log_is_final BEFORE UPDATE OR DELETE ON audit_log FOR EACH ROW EXECUTE FUNCTION audit_log_is_final();
DROP TRIGGER IF EXISTS trg_audit_log_not_emptied ON audit_log;
CREATE TRIGGER trg_audit_log_not_emptied BEFORE TRUNCATE ON audit_log FOR EACH STATEMENT EXECUTE FUNCTION audit_log_is_final();

-- 4. Who may open the two screens ----------------------------------------------------------------
INSERT INTO acl_permissions (code, module, module_label, function, admin_only, sort_order) VALUES
    ('login_activity.view', 'login_activity', 'Login Activity', 'view', FALSE, 131),
    ('audit_log.view',      'audit_log',      'Audit Log',      'view', TRUE,  341)
ON CONFLICT (code) DO NOTHING;
INSERT INTO acl_role_permissions (role_code, permission_code) VALUES
    ('ADMIN', 'login_activity.view'), ('ADMIN', 'audit_log.view'), ('INSTITUTE', 'login_activity.view')
ON CONFLICT DO NOTHING;
INSERT INTO acl_menu_items (menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order) VALUES
    ('login_activity', NULL, 'Access Control', 'Login Activity', '/login-activity', 'M10 17l5-5-5-5M15 12H3M14 4h5a1 1 0 011 1v14a1 1 0 01-1 1h-5', 'login_activity.view', TRUE, 172),
    ('audit_log',      NULL, 'Access Control', 'Audit Log',      '/audit-log',      'M6 3h9l4 4v14H6zM14 3v5h5M9 13h6M9 17h6M9 9h2', 'audit_log.view', TRUE, 174)
ON CONFLICT (menu_key) DO NOTHING;
-- One group for everything about people and what they may do.
UPDATE acl_menu_items SET section = 'Access Control', sort_order = 168 WHERE menu_key = 'users';
