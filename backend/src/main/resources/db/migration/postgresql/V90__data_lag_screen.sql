-- The Data Lag screen (design v5, 15.4 and 21.5): menu entry for the permissions V89 added.
-- V89 left the menu out because no screen existed yet. Administrators only; the platform value can be
-- changed by the Super Admin alone (DataLagService.update), and data_lag.edit is granted to no role here.
INSERT INTO acl_menu_items (menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order) VALUES
    ('data_lag', NULL, 'Administration', 'Data Lag', '/admin/data-lag', 'M12 7v5l3 2M21 12a9 9 0 11-18 0 9 9 0 0118 0z', 'data_lag.view', TRUE, 165)
ON CONFLICT (menu_key) DO NOTHING;
