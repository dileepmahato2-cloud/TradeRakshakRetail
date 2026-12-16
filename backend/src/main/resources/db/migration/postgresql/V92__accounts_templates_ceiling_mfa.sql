-- Phase 3 (design v5, sections 2 to 5): account statuses with reasons and 30-day restore, employee templates,
-- the institute ceiling on grants, two-factor for admins, and the sign-in and password settings.

-- ── Permission actions: the design adds Approve and Assign to View, Create, Edit, Delete, Export ──────────
ALTER TABLE acl_permissions DROP CONSTRAINT IF EXISTS acl_permissions_function_check;
ALTER TABLE acl_permissions ADD CONSTRAINT acl_permissions_function_check
    CHECK (function IN ('view', 'create', 'edit', 'delete', 'export', 'approve', 'assign'));

-- ── Account status (section 4) ───────────────────────────────────────────────────────────────────────
-- users.status keeps its lower-case words; the full set is now
-- pending, active, locked, inactive, suspended, deleted ('blocked' from older screens reads as suspended).
ALTER TABLE users ADD COLUMN IF NOT EXISTS status_reason        TEXT;
ALTER TABLE users ADD COLUMN IF NOT EXISTS status_changed_at    TIMESTAMP;
ALTER TABLE users ADD COLUMN IF NOT EXISTS status_changed_by    BIGINT;
ALTER TABLE users ADD COLUMN IF NOT EXISTS deleted_at           TIMESTAMP;
ALTER TABLE users ADD COLUMN IF NOT EXISTS status_before_delete TEXT;
UPDATE users SET status = 'suspended' WHERE lower(status) = 'blocked';

CREATE TABLE IF NOT EXISTS account_status_history (
    id          BIGSERIAL PRIMARY KEY,
    user_id     BIGINT    NOT NULL,
    old_status  TEXT,
    new_status  TEXT      NOT NULL,
    reason      TEXT      NOT NULL,
    changed_by  BIGINT,
    changed_at  TIMESTAMP NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS ix_account_status_history_user ON account_status_history (user_id, changed_at DESC);

-- ── Employee templates (section 3) ───────────────────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS acl_role_templates (
    code        TEXT PRIMARY KEY,
    label       TEXT NOT NULL,
    description TEXT NOT NULL,
    sort_order  INTEGER NOT NULL DEFAULT 0,
    updated_by  BIGINT,
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS acl_template_permissions (
    template_code   TEXT NOT NULL REFERENCES acl_role_templates(code) ON DELETE CASCADE,
    permission_code TEXT NOT NULL REFERENCES acl_permissions(code),
    PRIMARY KEY (template_code, permission_code)
);
-- Which template was last applied to a login (the grants themselves are acl_user_permissions rows).
CREATE TABLE IF NOT EXISTS acl_user_templates (
    user_id       BIGINT PRIMARY KEY,
    template_code TEXT NOT NULL REFERENCES acl_role_templates(code),
    applied_by    BIGINT,
    applied_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- ── Institute ceiling (section 3): an institute's users never hold more than the institute holds ─────────
-- No rows for an institute = no ceiling set yet (its users keep what their role gives, as before).
CREATE TABLE IF NOT EXISTS acl_institute_permissions (
    institution_id  BIGINT NOT NULL,
    permission_code TEXT   NOT NULL REFERENCES acl_permissions(code),
    updated_by      BIGINT,
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (institution_id, permission_code)
);

-- ── Two-factor (section 3 and 5): mfa_settings already exists (empty); TOTP secret is stored encrypted ─────
ALTER TABLE mfa_settings ADD COLUMN IF NOT EXISTS last_used_step BIGINT;
CREATE TABLE IF NOT EXISTS mfa_challenge (
    id          BIGSERIAL PRIMARY KEY,
    token_hash  TEXT      NOT NULL UNIQUE,      -- SHA-256 of the one-time ticket; the ticket itself is never stored
    user_id     BIGINT    NOT NULL,
    typed       TEXT,
    login_type  TEXT,
    ip          TEXT,
    device      TEXT,
    attempts    INTEGER   NOT NULL DEFAULT 0,
    expires_at  TIMESTAMP NOT NULL,
    created_at  TIMESTAMP NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS ix_mfa_challenge_expires ON mfa_challenge (expires_at);

-- ── New permissions (admin only) ─────────────────────────────────────────────────────────────────────
INSERT INTO acl_permissions (code, module, module_label, function, admin_only, sort_order) VALUES
    ('accounts.view',            'accounts',            'Accounts and status',  'view',   TRUE, 270),
    ('accounts.edit',            'accounts',            'Accounts and status',  'edit',   TRUE, 271),
    ('accounts.delete',          'accounts',            'Accounts and status',  'delete', TRUE, 272),
    ('employee_templates.view',  'employee_templates',  'Employee templates',   'view',   TRUE, 275),
    ('employee_templates.edit',  'employee_templates',  'Employee templates',   'edit',   TRUE, 276),
    ('employee_templates.assign','employee_templates',  'Employee templates',   'assign', TRUE, 277),
    ('institute_ceiling.view',   'institute_ceiling',   'Institute ceiling',    'view',   TRUE, 280),
    ('institute_ceiling.edit',   'institute_ceiling',   'Institute ceiling',    'edit',   TRUE, 281)
ON CONFLICT (code) DO NOTHING;
-- ADMIN may look at accounts and change status; deleting, templates and ceilings stay with the Super Admin
-- (who holds every permission) unless granted on the Permissions screen.
INSERT INTO acl_role_permissions (role_code, permission_code) VALUES
    ('ADMIN', 'accounts.view'), ('ADMIN', 'accounts.edit'),
    ('ADMIN', 'employee_templates.view'), ('ADMIN', 'institute_ceiling.view')
ON CONFLICT DO NOTHING;

-- ── Templates (section 3). Only permissions that exist today; the rest arrive with their phases. ─────────
INSERT INTO acl_role_templates (code, label, description, sort_order) VALUES
    ('SUPPORT',       'Support',       'View users, unlock, change status with a reason, read login activity, issues and feedback.', 10),
    ('SALES',         'Sales',         'Create retail users, institutes and distributors through User Hierarchy.', 20),
    ('FINANCE',       'Finance',       'Reports and users. Subscription, commission and payout permissions arrive with the distributor phase.', 30),
    ('CONTENT',       'Content',       'Event calendar today; learning modules arrive with the learning phase.', 40),
    ('BRAND_SETUP',   'Brand setup',   'White-label draft, preview and publish for assigned institutes; arrives with the white-label phase.', 50),
    ('DATA_OPERATOR', 'Data operator', 'View data jobs, run fetch and back-fill, upload files. No purge, restore or credential access.', 60),
    ('DATA_ADMIN',    'Data admin',    'All data operator functions plus cleanup, backup, restore and archive. Purge needs a Full Super Admin.', 70)
ON CONFLICT (code) DO NOTHING;
INSERT INTO acl_template_permissions (template_code, permission_code) VALUES
    ('SUPPORT', 'users.view'), ('SUPPORT', 'accounts.view'), ('SUPPORT', 'accounts.edit'), ('SUPPORT', 'login_activity.view'),
    ('SUPPORT', 'issues.view'), ('SUPPORT', 'issues.create'), ('SUPPORT', 'feedback.view'),
    ('SALES', 'users.view'), ('SALES', 'user_hierarchy.view'), ('SALES', 'user_hierarchy.create'), ('SALES', 'accounts.view'),
    ('FINANCE', 'users.view'), ('FINANCE', 'reports.view'),
    ('CONTENT', 'events_manage.view'), ('CONTENT', 'events_manage.edit'), ('CONTENT', 'events.view'),
    ('DATA_OPERATOR', 'data_warehouse.view'), ('DATA_OPERATOR', 'data_lag.view'),
    ('DATA_ADMIN', 'data_warehouse.view'), ('DATA_ADMIN', 'data_warehouse.edit'), ('DATA_ADMIN', 'data_lag.view'), ('DATA_ADMIN', 'data_lag.export')
ON CONFLICT DO NOTHING;

-- ── Settings (section 5) ─────────────────────────────────────────────────────────────────────────────
INSERT INTO application_settings (category, setting_key, setting_name, setting_value, data_type, default_value,
                                  min_value, max_value, description, is_editable, is_active, display_order, created_at)
VALUES
    ('SECURITY', 'security.mfa.admin_mode', 'Two-factor for admins and employees', 'PROMPT', 'STRING', 'PROMPT', NULL, NULL,
     'OFF, PROMPT (asked to set it up at every sign-in until done) or ENFORCE (nothing but the set-up screen works until done). '
     || 'Once a login has two-factor on, the code is always asked.', 1, 1, 10, to_char(now(), 'YYYY-MM-DD HH24:MI:SS')),
    ('SECURITY', 'security.password.breach_check_online', 'Check new passwords against breached lists online', 'true', 'BOOLEAN', 'true', NULL, NULL,
     'Sends only the first 5 characters of the password''s SHA-1 hash to the Have I Been Pwned range service (k-anonymity). '
     || 'A built-in list of common passwords is always checked.', 1, 1, 11, to_char(now(), 'YYYY-MM-DD HH24:MI:SS')),
    ('SECURITY', 'security.lockout.admin_after', 'Admin lock after wrong passwords', '5', 'INTEGER', '5', '3', '20',
     'Admins and employees: the login locks for the lock time after this many wrong passwords.', 1, 1, 12, to_char(now(), 'YYYY-MM-DD HH24:MI:SS')),
    ('SECURITY', 'security.lockout.user_after', 'User lock after wrong passwords', '10', 'INTEGER', '10', '5', '50',
     'Everyone else: lock after this many wrong passwords (NIST cites 10 as a sensible floor).', 1, 1, 13, to_char(now(), 'YYYY-MM-DD HH24:MI:SS')),
    ('SECURITY', 'security.lockout.minutes', 'Lock time (minutes)', '15', 'INTEGER', '15', '1', '1440',
     'How long a locked login waits.', 1, 1, 14, to_char(now(), 'YYYY-MM-DD HH24:MI:SS')),
    ('SECURITY', 'security.lockout.slow_from', 'Slow down from this wrong password', '3', 'INTEGER', '3', '1', '20',
     'From this wrong password on, each answer waits a little longer (up to 5 seconds).', 1, 1, 15, to_char(now(), 'YYYY-MM-DD HH24:MI:SS'))
ON CONFLICT (setting_key) DO NOTHING;

-- ── Menu ─────────────────────────────────────────────────────────────────────────────────────────────
INSERT INTO acl_menu_items (menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order) VALUES
    ('accounts',           NULL, 'Administration', 'Accounts',           '/admin/accounts',           'M3 7h18M3 12h18M3 17h12M19 15l2 2-4 4', 'accounts.view', TRUE, 152),
    ('employee_templates', NULL, 'Administration', 'Employee Templates', '/admin/employee-templates', 'M4 4h7v7H4zM13 4h7v7h-7zM4 13h7v7H4zM16.5 13v7M13 16.5h7', 'employee_templates.view', TRUE, 154),
    ('institute_ceiling',  NULL, 'Administration', 'Institute Ceiling',  '/admin/institute-ceiling',  'M3 21h18M5 21V10l7-6 7 6v11M9 21v-6h6v6', 'institute_ceiling.view', TRUE, 156),
    ('two_factor',         NULL, 'Settings',       'Two-factor',         '/two-factor',               'M12 3l8 3v6c0 5-3.5 8-8 9-4.5-1-8-4-8-9V6zM9 12l2 2 4-4', 'profile.view', FALSE, 195)
ON CONFLICT (menu_key) DO NOTHING;
