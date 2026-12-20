-- Undo V126 (condition markers on the shared rules). Run by hand only, then delete the V126 row from flyway_schema_history.
DELETE FROM acl_menu_items WHERE menu_key = 'scanner';
DELETE FROM acl_role_permissions WHERE permission_code IN ('rule_builder.view', 'rule_strategy.edit', 'rule_share.assign', 'scanner.view');
DELETE FROM acl_user_permissions WHERE permission_code IN ('rule_builder.view', 'rule_strategy.edit', 'rule_share.assign', 'scanner.view');
DELETE FROM acl_institute_permissions WHERE permission_code IN ('rule_builder.view', 'rule_strategy.edit', 'rule_share.assign', 'scanner.view');
DELETE FROM acl_template_permissions WHERE permission_code IN ('rule_builder.view', 'rule_strategy.edit', 'rule_share.assign', 'scanner.view');
DELETE FROM acl_permissions WHERE code IN ('rule_builder.view', 'rule_strategy.edit', 'rule_share.assign', 'scanner.view');
DROP TABLE IF EXISTS rule_role_limits;
DROP TRIGGER IF EXISTS trg_chart_condition_marker_drop_alerts ON chart_condition_marker;
DROP FUNCTION IF EXISTS chart_condition_marker_drop_alerts();
DELETE FROM chart_alert WHERE kind = 'condition';
ALTER TABLE chart_alert_sent DROP COLUMN IF EXISTS price;
ALTER TABLE chart_alert_sent DROP COLUMN IF EXISTS status;
ALTER TABLE chart_alert DROP COLUMN IF EXISTS notify;
ALTER TABLE chart_alert DROP COLUMN IF EXISTS telegram;
ALTER TABLE chart_alert DROP CONSTRAINT IF EXISTS chart_alert_kind_check;
ALTER TABLE chart_alert ADD CONSTRAINT chart_alert_kind_check CHECK (kind IN ('rule', 'strategy'));
DROP TABLE IF EXISTS chart_condition_marker;
DROP TABLE IF EXISTS rule_strategy;
