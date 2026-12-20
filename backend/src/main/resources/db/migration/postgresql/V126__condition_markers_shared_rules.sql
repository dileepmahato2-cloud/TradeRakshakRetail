-- Chart condition markers on the shared Strategy Builder (owner's task of 2026-12-18, which replaces the
-- earlier "Condition Markers" and "Strategy on the Chart" designs). One rule format and one engine
-- (tools/strategy-builder/src/core/rules.ts) serve the Scanner, the Chart and alerts.
--
-- rule_strategy           a saved rule ("My scans"): usable as a scan, as chart markers and for alerts.
-- chart_condition_marker  a condition marker on a person's chart: its own rule or a saved strategy, how it
--                         looks, its order and on/off state, and the clauses the person chose to ignore.
-- chart_alert             gains kind 'condition' (one marker), and per-alert "Send to Telegram" / "Notify me".
-- chart_alert_sent        gains what was done, so the screen can show each rule's alert history.
-- rule_role_limits        how many rules, clauses per rule and active markers each role may have (Super Admin).
--
-- Rules are JSON checked by the server before they are stored; nothing in them is ever run as code.
-- Nothing earlier is dropped: chart_marker_rule and its alerts keep working.

CREATE TABLE rule_strategy (
    id           BIGSERIAL   PRIMARY KEY,
    owner_id     BIGINT      NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    institute_id BIGINT,
    name         TEXT        NOT NULL CHECK (char_length(name) BETWEEN 1 AND 60),
    description  TEXT        NOT NULL DEFAULT '' CHECK (char_length(description) <= 300),
    definition   JSONB       NOT NULL,
    -- none: owner only; students: the owner's mapped students (a facilitator); institute: everyone in it
    shared       TEXT        NOT NULL DEFAULT 'none' CHECK (shared IN ('none', 'students', 'institute')),
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (owner_id, name)
);
CREATE INDEX idx_rule_strategy_institute ON rule_strategy (institute_id);

CREATE TABLE chart_condition_marker (
    id              BIGSERIAL   PRIMARY KEY,
    owner_id        BIGINT      NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    institute_id    BIGINT,
    name            TEXT        NOT NULL CHECK (char_length(name) BETWEEN 1 AND 40),
    -- the rule itself, or a copy of the saved strategy it came from (strategy_id says which)
    definition      JSONB       NOT NULL,
    strategy_id     BIGINT      REFERENCES rule_strategy(id) ON DELETE SET NULL,
    ignored_clauses JSONB       NOT NULL DEFAULT '[]',
    style           JSONB       NOT NULL,
    sort_order      INT         NOT NULL DEFAULT 0,
    active          BOOLEAN     NOT NULL DEFAULT TRUE,
    shared          TEXT        NOT NULL DEFAULT 'none' CHECK (shared IN ('none', 'students', 'institute')),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (owner_id, name)
);
CREATE INDEX idx_chart_condition_marker_owner ON chart_condition_marker (owner_id, sort_order);
CREATE INDEX idx_chart_condition_marker_institute ON chart_condition_marker (institute_id);

ALTER TABLE chart_alert DROP CONSTRAINT chart_alert_kind_check;
ALTER TABLE chart_alert ADD CONSTRAINT chart_alert_kind_check CHECK (kind IN ('rule', 'strategy', 'condition'));
ALTER TABLE chart_alert ADD COLUMN telegram BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE chart_alert ADD COLUMN notify   BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE chart_alert_sent ADD COLUMN status TEXT;
ALTER TABLE chart_alert_sent ADD COLUMN price  NUMERIC(14, 2);

-- A deleted condition marker takes its alert with it.
CREATE FUNCTION chart_condition_marker_drop_alerts() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    DELETE FROM chart_alert WHERE kind = 'condition' AND ref_id = OLD.id;
    RETURN OLD;
END $$;
CREATE TRIGGER trg_chart_condition_marker_drop_alerts AFTER DELETE ON chart_condition_marker
    FOR EACH ROW EXECUTE FUNCTION chart_condition_marker_drop_alerts();

CREATE TABLE rule_role_limits (
    role_code          TEXT PRIMARY KEY,
    max_rules          INT  NOT NULL CHECK (max_rules BETWEEN 0 AND 500),
    max_clauses        INT  NOT NULL CHECK (max_clauses BETWEEN 1 AND 40),
    max_active_markers INT  NOT NULL CHECK (max_active_markers BETWEEN 0 AND 20),
    updated_at         TIMESTAMPTZ NOT NULL DEFAULT now()
);
INSERT INTO rule_role_limits (role_code, max_rules, max_clauses, max_active_markers) VALUES
    ('STUDENT', 20, 10, 5), ('RETAIL', 30, 15, 10), ('DISTRIBUTOR', 30, 15, 10),
    ('FACILITATOR', 50, 20, 10), ('INSTITUTE', 100, 20, 10), ('STAFF', 30, 15, 10), ('ADMIN', 100, 20, 10),
    ('SUPER_ADMIN', 500, 40, 20)
ON CONFLICT (role_code) DO NOTHING;

-- The five permissions of the task. Two existed (V116) and keep their codes; three are new.
--   Use markers                     chart_marker.edit      (V116)
--   Use strategy builder in chart   rule_builder.view       new
--   Save strategies                 rule_strategy.edit     new
--   Share strategies                rule_share.assign    new
--   Send marker alerts              chart_alert.create     (V116)
-- plus the Scanner screen itself:   scanner.view           new
INSERT INTO acl_permissions (code, module, module_label, function, admin_only, sort_order) VALUES
    ('rule_builder.view',    'rule_builder',  'Chart: use strategy builder in chart', 'view',   FALSE, 13),
    ('rule_strategy.edit',  'rule_strategy', 'Strategies: save strategies',          'edit',   FALSE, 13),
    ('rule_share.assign', 'rule_share',    'Strategies: share strategies',         'assign', FALSE, 13),
    ('scanner.view',        'scanner',       'Scanner: run scans',                   'view',   FALSE, 13)
ON CONFLICT (code) DO NOTHING;

-- Learner, subscriber and institute roles get them for their own work; sharing is for the roles that
-- have someone to share with (a facilitator's students, an institute). Employees get nothing here: the
-- Super Admin grants per login. As in V116 these are not added to any institute ceiling, so an Institute
-- Admin passes them on only within the ceiling the Super Admin sets.
INSERT INTO acl_role_permissions (role_code, permission_code)
SELECT r.role_code, p.code
  FROM (VALUES ('RETAIL'), ('DISTRIBUTOR'), ('STUDENT'), ('FACILITATOR'), ('INSTITUTE')) AS r(role_code)
 CROSS JOIN (VALUES ('rule_builder.view'), ('rule_strategy.edit'), ('scanner.view')) AS p(code)
ON CONFLICT DO NOTHING;
INSERT INTO acl_role_permissions (role_code, permission_code) VALUES
    ('FACILITATOR', 'rule_share.assign'), ('INSTITUTE', 'rule_share.assign')
ON CONFLICT DO NOTHING;

-- The menu: Market Analytics > Scanner, after Chart.
INSERT INTO acl_menu_items (menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order) VALUES
    ('scanner', NULL, 'Market Analytics', 'Scanner', '/scanner', 'M11 4a7 7 0 1 0 0 14 7 7 0 0 0 0-14zM21 21l-4.3-4.3M8 11h6M11 8v6', 'scanner.view', TRUE, 12)
ON CONFLICT (menu_key) DO NOTHING;
