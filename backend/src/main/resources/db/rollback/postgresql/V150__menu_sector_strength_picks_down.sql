-- Undo V150: menus and permissions as they were. Grants of the two permissions are removed with them.
DELETE FROM acl_menu_items WHERE menu_key IN ('data_warehouse_page', 'market_data_page', 'sector_strength');
UPDATE acl_menu_items SET route = '/stock-tracker' WHERE menu_key = 'stock_upload';
UPDATE acl_menu_items SET route = '/stock-tracker/upload' WHERE menu_key = 'stock_upload_page';
UPDATE acl_menu_items SET route = '/stock-tracker/eligible', label = 'Eligible Stocks' WHERE menu_key = 'stock_eligible_page';
UPDATE acl_menu_items SET route = '/stock-tracker/top5' WHERE menu_key = 'stock_top5_page';
INSERT INTO acl_menu_items (menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order) VALUES
    ('tracker', NULL, 'Market Intelligence', 'Market Health Checkup', '/market-breadth',
     'M3 3h7v9H3zM14 3h7v5h-7zM14 12h7v9h-7zM3 16h7v5H3z', 'tracker.view', TRUE, 200)
ON CONFLICT (menu_key) DO NOTHING;
DELETE FROM acl_user_permissions WHERE permission_code IN ('stock_picks.view', 'sector_labels.view');
DELETE FROM acl_role_permissions WHERE permission_code IN ('stock_picks.view', 'sector_labels.view');
DELETE FROM acl_permissions WHERE code IN ('stock_picks.view', 'sector_labels.view');
UPDATE feature_configs SET feature_name = 'Sahi-Style Ranking Engine' WHERE feature_key = 'stock_tracker_ranking' AND feature_name = 'Multi-Factor Ranking Engine';
DELETE FROM flyway_schema_history WHERE version = '150';
