-- Prompt 4, Part A: the new menus, and the two permissions of the spec.
--
-- stock_picks.view (STOCK_PICKS): the Stock Picks tab and API. Not given to any role here; even Admins
--   need it granted. Only the Super Admin can grant it (PermissionService.SUPER_ADMIN_GRANTS).
-- sector_labels.view (SECTOR_ACTION_LABELS): the action wording on Sector Strength and Stock Outlook.
--   Admins hold it through their role; others only when the Super Admin grants it.
INSERT INTO acl_permissions (code, module, module_label, function, admin_only, sort_order) VALUES
    ('stock_picks.view',      'stock_picks', 'Stock Picks',            'view', FALSE, 335),
    ('sector_labels.view', 'sector_labels', 'Sector Strength action labels', 'view', FALSE, 205)
ON CONFLICT (code) DO NOTHING;
INSERT INTO acl_role_permissions (role_code, permission_code, updated_by)
SELECT 'ADMIN', 'sector_labels.view', NULL
WHERE NOT EXISTS (SELECT 1 FROM acl_role_permissions WHERE role_code = 'ADMIN' AND permission_code = 'sector_labels.view');

-- Market Health Checkup moves into Home; Sector Strength takes its place (third item, so the phone bar
-- shows Sectors). The old route /market-breadth redirects to /home in the app.
DELETE FROM acl_menu_items WHERE menu_key = 'tracker';
INSERT INTO acl_menu_items (menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order) VALUES
    ('sector_strength', NULL, 'Market Intelligence', 'Sector Strength', '/sector-strength',
     'M4 20V10m6 10V4m6 16v-7m6 7V8', 'tracker.view', TRUE, 200)
ON CONFLICT (menu_key) DO NOTHING;

-- Stock Upload pages move to /stock-upload/*; Eligible Stocks becomes "Eligible Stock" with two tabs.
UPDATE acl_menu_items SET route = '/stock-upload' WHERE menu_key = 'stock_upload';
UPDATE acl_menu_items SET route = '/stock-upload/upload' WHERE menu_key = 'stock_upload_page';
UPDATE acl_menu_items SET route = '/stock-upload/eligible', label = 'Eligible Stock' WHERE menu_key = 'stock_eligible_page';
UPDATE acl_menu_items SET route = '/stock-upload/top5' WHERE menu_key = 'stock_top5_page';

-- Data Warehouse becomes a parent: the existing page, plus Market Data Upload & Backfill (Admins).
INSERT INTO acl_menu_items (menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order) VALUES
    ('data_warehouse_page', 'data_warehouse', 'Market Intelligence', 'Data Warehouse', '/data', NULL, 'data_warehouse.view', TRUE, 241),
    ('market_data_page', 'data_warehouse', 'Market Intelligence', 'Market Data Upload & Backfill', '/data-warehouse/market-data', NULL, 'data_warehouse.edit', TRUE, 242)
ON CONFLICT (menu_key) DO NOTHING;

-- No outside app is named anywhere on screen (Prompt 4): the feature label V15 seeded is reworded.
UPDATE feature_configs SET feature_name = 'Multi-Factor Ranking Engine' WHERE feature_key = 'stock_tracker_ranking' AND feature_name LIKE 'Sahi%';
