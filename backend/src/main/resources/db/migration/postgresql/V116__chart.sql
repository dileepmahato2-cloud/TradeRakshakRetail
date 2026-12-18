-- Chart menu (2026-12-17), phase 1: the screen, its watchlist and every Chart permission.
--
-- Prices are not stored: they come from the chart data provider (demo data for now) through
-- ChartService, which applies the data lag. Only the user's own choices are stored here.

CREATE TABLE chart_watchlist (
    id           BIGSERIAL   PRIMARY KEY,
    owner_id     BIGINT      NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    institute_id BIGINT,
    symbol       TEXT        NOT NULL CHECK (symbol ~ '^[A-Z0-9&._-]{1,30}$'),
    sort_order   INT         NOT NULL DEFAULT 0,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (owner_id, symbol)
);
CREATE INDEX idx_chart_watchlist_institute ON chart_watchlist (institute_id);

-- The permissions of the Chart (all phases). A permission's function must be one of
-- view/create/edit/delete/export/approve/assign, so each is its own module under "Chart".
INSERT INTO acl_permissions (code, module, module_label, function, admin_only, sort_order) VALUES
    ('chart.view',           'chart',           'Chart: view chart',              'view',   FALSE, 13),
    ('chart_indicator.view', 'chart_indicator', 'Chart: use indicators',          'view',   FALSE, 13),
    ('chart_drawing.edit',   'chart_drawing',   'Chart: use drawing tools',       'edit',   FALSE, 13),
    ('chart_layout.edit',    'chart_layout',    'Chart: save layouts',            'edit',   FALSE, 13),
    ('chart_builder.edit',   'chart_builder',   'Chart: use indicator builder',   'edit',   FALSE, 13),
    ('chart_share.assign',   'chart_share',     'Chart: share indicators',        'assign', FALSE, 13),
    ('chart_marker.edit',    'chart_marker',    'Chart: use markers',             'edit',   FALSE, 13),
    ('chart_strategy.view',  'chart_strategy',  'Chart: run strategy on chart',   'view',   FALSE, 13),
    ('chart_alert.create',   'chart_alert',     'Chart: send marker alerts',      'create', FALSE, 13),
    ('chart_others.view',    'chart_others',    'Chart: view others'' chart items', 'view', FALSE, 13)
ON CONFLICT (code) DO NOTHING;

-- Learner, subscriber and institute roles get the Chart for their own work; facilitators and
-- institute admins may also look at others' (their students / their institute), read-only.
-- Employees (STAFF, ADMIN) get nothing here: the Super Admin grants it per login. Institutes with
-- a ceiling keep it: these are not added to any ceiling, so an Institute Admin can pass them on
-- only once the Super Admin raises that institute's ceiling.
INSERT INTO acl_role_permissions (role_code, permission_code)
SELECT r.role_code, p.code
  FROM (VALUES ('RETAIL'), ('DISTRIBUTOR'), ('STUDENT'), ('FACILITATOR'), ('INSTITUTE')) AS r(role_code)
 CROSS JOIN (VALUES ('chart.view'), ('chart_indicator.view'), ('chart_drawing.edit'), ('chart_layout.edit'),
                    ('chart_builder.edit'), ('chart_share.assign'), ('chart_marker.edit'), ('chart_strategy.view'),
                    ('chart_alert.create')) AS p(code)
ON CONFLICT DO NOTHING;
INSERT INTO acl_role_permissions (role_code, permission_code) VALUES
    ('FACILITATOR', 'chart_others.view'), ('INSTITUTE', 'chart_others.view')
ON CONFLICT DO NOTHING;

-- The menu: Market Analytics > Chart, next to Qualified Stocks.
INSERT INTO acl_menu_items (menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order) VALUES
    ('chart', NULL, 'Market Analytics', 'Chart', '/chart', 'M3 3v18h18M7 15l4-4 3 3 5-6M7 8v3M11 6v4M15 9v3', 'chart.view', TRUE, 11)
ON CONFLICT (menu_key) DO NOTHING;
