-- Global and personal kill switch (design v5 6.8 and 6.11; Function Identification BR "Global and
-- personal kill switch", Adopt). Stops REAL orders only; paper trading is not money and carries on.
--   ALL         every real order on the platform                     (Super Admin)
--   BROKER      every real order through one broker, target = code   (Super Admin)
--   CONNECTION  one saved broker login, target = broker_credentials.id (Super Admin)
--   USER        one person's own orders, target = users.id           (that person)
-- A row is one switch-on; clearing it keeps the row, so the table is its own history.
CREATE TABLE IF NOT EXISTS trading_kill_switch (
    id          BIGSERIAL PRIMARY KEY,
    scope       VARCHAR(12) NOT NULL CHECK (scope IN ('ALL','BROKER','CONNECTION','USER')),
    target      VARCHAR(64),
    reason      TEXT NOT NULL,
    set_by      BIGINT NOT NULL,
    set_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    cleared_by  BIGINT,
    cleared_at  TIMESTAMPTZ,
    clear_note  TEXT
);
-- At most one live switch per scope and target.
CREATE UNIQUE INDEX IF NOT EXISTS idx_kill_switch_live
    ON trading_kill_switch (scope, coalesce(target, '')) WHERE cleared_at IS NULL;

INSERT INTO acl_permissions (code, module, module_label, function, admin_only, sort_order) VALUES
    ('kill_switch.view', 'kill_switch', 'Kill Switch', 'view', TRUE, 166),
    ('kill_switch.edit', 'kill_switch', 'Kill Switch', 'edit', TRUE, 167)
ON CONFLICT (code) DO NOTHING;

-- Admins may look; only the Super Admin (who holds every permission) is given the switch itself.
INSERT INTO acl_role_permissions (role_code, permission_code) VALUES ('ADMIN', 'kill_switch.view')
ON CONFLICT DO NOTHING;

INSERT INTO acl_menu_items (menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order) VALUES
    ('kill_switch', NULL, 'Administration', 'Kill Switch', '/admin/kill-switch',
     'M12 2v10M18.4 6.6a9 9 0 11-12.8 0', 'kill_switch.view', TRUE, 166)
ON CONFLICT (menu_key) DO NOTHING;
