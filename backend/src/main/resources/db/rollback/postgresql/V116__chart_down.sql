-- Undo V116 (Chart, phase 1). Run by hand only, then delete the V116 row from flyway_schema_history.
DELETE FROM acl_menu_items WHERE menu_key = 'chart';
DELETE FROM acl_role_permissions WHERE permission_code LIKE 'chart%';
DELETE FROM acl_user_permissions WHERE permission_code LIKE 'chart%';
DELETE FROM acl_institute_permissions WHERE permission_code LIKE 'chart%';
DELETE FROM acl_template_permissions WHERE permission_code LIKE 'chart%';
DELETE FROM acl_permissions WHERE code IN ('chart.view', 'chart_indicator.view', 'chart_drawing.edit', 'chart_layout.edit',
    'chart_builder.edit', 'chart_share.assign', 'chart_marker.edit', 'chart_strategy.view', 'chart_alert.create', 'chart_others.view');
DROP TABLE IF EXISTS chart_watchlist;
