-- Phase 1 of ACCESS-CONTROL-AND-QUALIFIED-STOCKS-PLAN.md: roles, permissions, and the menu as data.
-- Only adds: one calculated column on users, and new tables. Nothing existing is changed or removed.

-- 1. The role of every login, worked out by the database from the existing user type and institute,
--    so it can never disagree with them. PREVIEW-ROLES.sh prints the same thing before this runs.
ALTER TABLE users ADD COLUMN IF NOT EXISTS role_code TEXT GENERATED ALWAYS AS (
    CASE regexp_replace(lower(trim(COALESCE(NULLIF(trim(user_type), ''), role, ''))), '[^a-z0-9]+', '_', 'g')
        WHEN 'super_admin'       THEN 'SUPER_ADMIN'
        WHEN 'platform_admin'    THEN 'ADMIN'
        WHEN 'admin'             THEN 'ADMIN'
        WHEN 'institution_admin' THEN 'INSTITUTE'
        WHEN 'trainer'           THEN 'FACILITATOR'
        WHEN 'distributor'       THEN 'DISTRIBUTOR'
        WHEN 'paid_subscriber'   THEN CASE WHEN COALESCE(institution_id, 1) = 1 THEN 'RETAIL' ELSE 'STUDENT' END
        WHEN 'free_trial'        THEN CASE WHEN COALESCE(institution_id, 1) = 1 THEN 'RETAIL' ELSE 'STUDENT' END
        WHEN 'user'              THEN CASE WHEN COALESCE(institution_id, 1) = 1 THEN 'RETAIL' ELSE 'STUDENT' END
        WHEN 'level_1'           THEN CASE WHEN COALESCE(institution_id, 1) = 1 THEN 'RETAIL' ELSE 'STUDENT' END
        WHEN 'level_2'           THEN CASE WHEN COALESCE(institution_id, 1) = 1 THEN 'RETAIL' ELSE 'STUDENT' END
        WHEN 'level_3'           THEN CASE WHEN COALESCE(institution_id, 1) = 1 THEN 'RETAIL' ELSE 'STUDENT' END
        WHEN 'agent_l1'          THEN CASE WHEN COALESCE(institution_id, 1) = 1 THEN 'RETAIL' ELSE 'STUDENT' END
        WHEN 'agent_l2'          THEN CASE WHEN COALESCE(institution_id, 1) = 1 THEN 'RETAIL' ELSE 'STUDENT' END
        WHEN 'agent_l3'          THEN CASE WHEN COALESCE(institution_id, 1) = 1 THEN 'RETAIL' ELSE 'STUDENT' END
        ELSE 'STAFF'
    END) STORED;
CREATE INDEX IF NOT EXISTS ix_users_role_code ON users (role_code);

-- 2. The tables. acl_ because permissions and role_permissions already exist with another shape.
CREATE TABLE IF NOT EXISTS acl_roles (
    code       TEXT PRIMARY KEY,
    label      TEXT NOT NULL,
    note       TEXT,
    locked     BOOLEAN NOT NULL DEFAULT FALSE,   -- cannot be edited on the Permissions screen
    sort_order INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS acl_permissions (
    code         TEXT PRIMARY KEY,               -- module.function
    module       TEXT NOT NULL,
    module_label TEXT NOT NULL,
    function     TEXT NOT NULL CHECK (function IN ('view', 'create', 'edit', 'delete', 'export')),
    admin_only   BOOLEAN NOT NULL,               -- can never be given to a role other than an administrator's
    sort_order   INTEGER NOT NULL,
    CHECK (code = module || '.' || function)
);
CREATE TABLE IF NOT EXISTS acl_role_permissions (   -- a row means allowed
    role_code       TEXT NOT NULL REFERENCES acl_roles(code),
    permission_code TEXT NOT NULL REFERENCES acl_permissions(code),
    updated_by      BIGINT,
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (role_code, permission_code)
);
CREATE TABLE IF NOT EXISTS acl_user_permissions (   -- overrides the role for one login
    user_id         BIGINT NOT NULL,
    permission_code TEXT NOT NULL REFERENCES acl_permissions(code),
    allowed         BOOLEAN NOT NULL,
    updated_by      BIGINT,
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, permission_code)
);
CREATE TABLE IF NOT EXISTS acl_menu_items (
    menu_key        TEXT PRIMARY KEY,
    parent_key      TEXT REFERENCES acl_menu_items(menu_key),
    section         TEXT NOT NULL,
    label           TEXT NOT NULL,
    route           TEXT NOT NULL,
    icon            TEXT,                        -- the d attribute of a 24x24 stroked path
    permission_code TEXT NOT NULL REFERENCES acl_permissions(code),
    for_admin       BOOLEAN NOT NULL DEFAULT TRUE,
    sort_order      INTEGER NOT NULL
);

-- 3. LOG: nothing new is refused, only written down. ENFORCE: refused.
CREATE TABLE IF NOT EXISTS acl_mode (
    id         INTEGER PRIMARY KEY CHECK (id = 1),
    mode       TEXT NOT NULL CHECK (mode IN ('LOG', 'ENFORCE')),
    changed_by BIGINT,
    changed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
-- A brand-new install has nobody to surprise, so it starts protected.
INSERT INTO acl_mode (id, mode)
SELECT 1, CASE WHEN EXISTS (SELECT 1 FROM users WHERE COALESCE(login_count, 0) > 0) THEN 'LOG' ELSE 'ENFORCE' END
ON CONFLICT (id) DO NOTHING;

CREATE TABLE IF NOT EXISTS acl_refusals (
    role_code    TEXT NOT NULL,
    method       TEXT NOT NULL,
    endpoint     TEXT NOT NULL,
    blocked      BOOLEAN NOT NULL,               -- FALSE: would have been refused
    needed       TEXT,
    hits         BIGINT NOT NULL DEFAULT 0,
    last_user_id BIGINT,
    first_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (role_code, method, endpoint, blocked)
);

INSERT INTO acl_roles (code, label, note, locked, sort_order) VALUES
    ('SUPER_ADMIN', 'Super Admin',        'Always has everything.',                              TRUE,  1),
    ('ADMIN',       'Admin',              'Runs the platform.',                                  FALSE, 2),
    ('RETAIL',      'Retail',             'A subscriber of the main site.',                      FALSE, 3),
    ('INSTITUTE',   'Training Institute', 'Manages the people of one institute.',                FALSE, 4),
    ('FACILITATOR', 'Facilitator',        'A trainer of an institute.',                          FALSE, 5),
    ('STUDENT',     'Student',            'A learner of an institute.',                          FALSE, 6),
    ('STAFF',       'Staff',              'Compliance, research, sales and support logins.',     FALSE, 7),
    ('DISTRIBUTOR', 'Distributor',        'Coming soon: these logins cannot sign in yet.',       TRUE,  8)
ON CONFLICT (code) DO NOTHING;

-- 4. What can be allowed. f: the functions a module has.
INSERT INTO acl_permissions (code, module, module_label, function, admin_only, sort_order)
SELECT m.module || '.' || f.fn, m.module, m.label, f.fn, m.admin_only, m.ord * 10 + f.n
FROM (VALUES
    ('dashboard',       'Dashboard',                     FALSE,  1, 'view'),
    ('trading',         'Trading (paper)',               FALSE,  2, 'view,create,edit,delete'),
    ('journal',         'Trade Journal',                 FALSE,  3, 'view,create,edit,delete,export'),
    ('pnl',             'Profit & Loss',                 FALSE,  4, 'view'),
    ('events',          'Events Calendar',               FALSE,  5, 'view'),
    ('broker',          'Broker connection',             FALSE,  6, 'view,edit'),
    ('my_logic',        'My Logic (Strategy Builder)',   FALSE,  7, 'view,create,edit,delete'),
    ('reports',         'Reports',                       FALSE,  8, 'view'),
    ('user_hierarchy',  'User Hierarchy',                FALSE,  9, 'view,create,edit'),
    ('profile',         'Profile',                       FALSE, 10, 'view,edit'),
    ('issues',          'Issues',                        FALSE, 11, 'view,create'),
    ('feedback',        'Feedback',                      FALSE, 12, 'view,create'),
    ('tracker',         'Stock Tracker Dashboard',       TRUE,  20, 'view,edit'),
    ('stock_upload',    'Stock Upload',                  TRUE,  21, 'view,edit'),
    ('real_trading',    'Real orders',                   TRUE,  22, 'create'),
    ('data_warehouse',  'Data Warehouse',                TRUE,  23, 'view,edit'),
    ('events_manage',   'Events Calendar: manage',       TRUE,  24, 'view,edit'),
    ('fno_signals',     'F&O Volume Sell',               TRUE,  25, 'view,edit'),
    ('auto_trade',      'Auto Buy & Sell',               TRUE,  26, 'view,edit'),
    ('strategy_tester', 'Strategy Tester',               TRUE,  27, 'view,edit'),
    ('users',           'Users & subscriptions',         TRUE,  28, 'view,edit'),
    ('unusual_alerts',  'Unusual Alerts & compliance',   TRUE,  29, 'view'),
    ('indicator',       'Indicator Engine',              TRUE,  30, 'view,edit'),
    ('system',          'System Settings',               TRUE,  31, 'view,edit'),
    ('other_tools',     'Screens outside the menu',      TRUE,  32, 'view,edit'),
    ('permissions',     'Permissions',                   TRUE,  33, 'view,edit')
) AS m(module, label, admin_only, ord, fns)
CROSS JOIN LATERAL (
    SELECT fn, array_position(ARRAY['view','create','edit','delete','export'], fn) AS n
    FROM unnest(string_to_array(m.fns, ',')) AS fn
) f
ON CONFLICT (code) DO NOTHING;

-- 5. The starting point, as approved in the plan. Changed later on the Permissions screen.
INSERT INTO acl_role_permissions (role_code, permission_code)
SELECT r.role_code, p.code
FROM (VALUES
    ('RETAIL',      ARRAY['dashboard','trading','journal','pnl','events','broker','reports','profile','issues','feedback']),
    ('STUDENT',     ARRAY['dashboard','trading','journal','pnl','events','profile','issues','feedback']),
    ('INSTITUTE',   ARRAY['dashboard','reports','user_hierarchy','profile','issues','feedback']),
    ('FACILITATOR', ARRAY['dashboard','profile','issues','feedback']),
    ('STAFF',       ARRAY['profile'])
) AS r(role_code, modules)
JOIN acl_permissions p ON p.module = ANY (r.modules) AND NOT p.admin_only
WHERE NOT (r.role_code = 'STUDENT' AND p.function = 'export')
ON CONFLICT DO NOTHING;
INSERT INTO acl_role_permissions (role_code, permission_code)
SELECT 'ADMIN', code FROM acl_permissions WHERE code <> 'permissions.edit'
ON CONFLICT DO NOTHING;

-- 6. The sidebar, in today's order.
INSERT INTO acl_menu_items (menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order) VALUES
    ('home',            NULL,      'Market Analytics', 'Dashboard',               '/home',                 'M3 11l9-8 9 8v9a1 1 0 01-1 1h-5v-6H9v6H4a1 1 0 01-1-1z', 'dashboard.view', FALSE, 5),
    ('tracker',         NULL,      'Market Analytics', 'Stock Tracker Dashboard', '/market-breadth',       'M3 3h7v9H3zM14 3h7v5h-7zM14 12h7v9h-7zM3 16h7v5H3z', 'tracker.view', TRUE, 10),
    ('stock_upload',    NULL,      'Market Analytics', 'Stock Upload',            '/stock-tracker',        'M12 15V4m0 0L8 8m4-4l4 4M4 15v4a1 1 0 001 1h14a1 1 0 001-1v-4', 'stock_upload.view', TRUE, 20),
    ('trading',         NULL,      'Market Analytics', 'Trading',                 '/trading',              'M3 17l6-6 4 4 8-8M15 7h6v6', 'trading.view', TRUE, 30),
    ('journal',         NULL,      'Market Analytics', 'Trade Journal',           '/journal',              'M5 4a1 1 0 011-1h13v18H6a1 1 0 01-1-1zM9 7h6M9 11h6M5 17h14', 'journal.view', TRUE, 40),
    ('journal_all',     'journal', 'Market Analytics', 'All Trade Details',       '/journal/all',          NULL, 'journal.view',   TRUE, 41),
    ('journal_open',    'journal', 'Market Analytics', 'Open Manual Positions',   '/journal/open',         NULL, 'journal.view',   TRUE, 42),
    ('journal_record',  'journal', 'Market Analytics', 'Record Trade',            '/journal/record',       NULL, 'journal.create', TRUE, 43),
    ('journal_sync',    'journal', 'Market Analytics', 'Sync with Broker',        '/journal/sync',         NULL, 'broker.view',    TRUE, 44),
    ('pnl',             NULL,      'Market Analytics', 'Profit & Loss',           '/pnl',                  'M4 20V10M10 20V4M16 20v-7M22 20H2', 'pnl.view', TRUE, 50),
    ('data_warehouse',  NULL,      'Market Analytics', 'Data Warehouse',          '/data',                 'M4 6c0-1.7 3.6-3 8-3s8 1.3 8 3-3.6 3-8 3-8-1.3-8-3zM4 6v12c0 1.7 3.6 3 8 3s8-1.3 8-3V6M4 12c0 1.7 3.6 3 8 3s8-1.3 8-3', 'data_warehouse.view', TRUE, 60),
    ('events',          NULL,      'Market Analytics', 'Events Calendar',         '/events',               'M4 6h16v14H4zM4 10h16M8 3v4M16 3v4', 'events.view', TRUE, 70),
    ('broker',          NULL,      'Market Analytics', 'Broker',                  '/broker',               'M3 21h18M5 21V10l7-5 7 5v11M10 21v-5h4v5', 'broker.view', TRUE, 80),
    ('reports',         NULL,      'Market Analytics', 'Reports',                 '/reports',              'M7 3h7l5 5v13H7zM14 3v5h5M10 13h6M10 17h6', 'reports.view', TRUE, 90),
    ('fno_signals',     NULL,      'Future & Option',  'F&O Volume Sell',         '/futures-options',      'M3 17l6-6 4 4 8-8M21 7v6M21 7h-6M4 21h16', 'fno_signals.view', TRUE, 100),
    ('auto_trade',      NULL,      'Strategy',         'Auto Buy & Sell',         '/auto-trade',           'M13 3L4 14h7l-1 7 9-11h-7z', 'auto_trade.view', TRUE, 110),
    ('my_logic',        NULL,      'Strategy',         'Strategy Builder',        '/strategy-builder',     'M4 4h6v6H4zM14 4h6v6h-6zM4 14h6v6H4zM17 14v6M14 17h6', 'my_logic.view', TRUE, 120),
    ('strategy_tester', NULL,      'Strategy',         'Strategy Tester',         '/strategy-tester',      'M9 3h6M10 3v6l-5 9a2 2 0 002 3h10a2 2 0 002-3l-5-9V3', 'strategy_tester.view', TRUE, 130),
    ('user_hierarchy',  NULL,      'User Management',  'User Hierarchy',          '/user-hierarchy',       'M12 3v5M5 13v-2.5h14V13M10 3h4v5h-4zM3 13h4v5H3zM17 13h4v5h-4z', 'user_hierarchy.view', TRUE, 140),
    ('users',           NULL,      'Administration',   'Users',                   '/users',                'M16 19v-1a4 4 0 00-4-4H6a4 4 0 00-4 4v1M9 11a3.5 3.5 0 100-7 3.5 3.5 0 000 7zM22 19v-1a4 4 0 00-3-3.9M16 4.1a3.5 3.5 0 010 6.8', 'users.view', TRUE, 150),
    ('unusual_alerts',  NULL,      'Administration',   'Unusual Alerts',          '/admin/unusual-alerts', 'M6 16v-5a6 6 0 1112 0v5l2 2H4zM10 21h4', 'unusual_alerts.view', TRUE, 160),
    ('permissions',     NULL,      'Access Control',   'Permissions',             '/permissions',          'M12 3l8 3v6c0 4.5-3.2 7.7-8 9-4.8-1.3-8-4.5-8-9V6zM9 12l2 2 4-4', 'permissions.view', TRUE, 170),
    ('indicator',       NULL,      'Settings',         'Indicator Engine',        '/indicator-settings',   'M4 7h10M18 7h2M4 17h4M12 17h8M16 5v4M10 15v4', 'indicator.view', TRUE, 180),
    ('profile',         NULL,      'Settings',         'Profile',                 '/profile',              'M12 12a4 4 0 100-8 4 4 0 000 8zM4 21a8 8 0 0116 0', 'profile.view', TRUE, 190),
    ('issues',          NULL,      'Settings',         'Issues',                  '/issues',               'M12 8v5M12 16.5v.5M10.3 3.9L2.6 17a2 2 0 001.7 3h15.4a2 2 0 001.7-3L13.7 3.9a2 2 0 00-3.4 0z', 'issues.view', TRUE, 200),
    ('feedback',        NULL,      'Settings',         'Feedback',                '/feedback',             'M4 5h16v11H9l-5 4z', 'feedback.view', TRUE, 210)
ON CONFLICT (menu_key) DO NOTHING;

-- 7. The last active super admin can never be removed, demoted or switched off, whatever code asks.
--    AFTER, because a calculated column is not filled in yet before the row is written.
CREATE OR REPLACE FUNCTION keep_one_super_admin() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.role_code = 'SUPER_ADMIN' AND lower(OLD.status) = 'active' THEN
        PERFORM pg_advisory_xact_lock(hashtext('keep_one_super_admin'));   -- two at once, each removing the other
        IF NOT EXISTS (SELECT 1 FROM users WHERE role_code = 'SUPER_ADMIN' AND lower(status) = 'active') THEN
            RAISE EXCEPTION 'This is the only active super admin. Make another one first.';
        END IF;
    END IF;
    RETURN NULL;
END $$;
DROP TRIGGER IF EXISTS trg_keep_one_super_admin ON users;
CREATE TRIGGER trg_keep_one_super_admin AFTER DELETE OR UPDATE OF user_type, role, status ON users
    FOR EACH ROW EXECUTE FUNCTION keep_one_super_admin();

-- Overrides belong to their login.
CREATE OR REPLACE FUNCTION drop_user_permissions() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    DELETE FROM acl_user_permissions WHERE user_id = OLD.id;
    RETURN NULL;
END $$;
DROP TRIGGER IF EXISTS trg_drop_user_permissions ON users;
CREATE TRIGGER trg_drop_user_permissions AFTER DELETE ON users FOR EACH ROW EXECUTE FUNCTION drop_user_permissions();
