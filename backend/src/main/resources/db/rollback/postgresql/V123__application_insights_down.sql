-- Undo V123 (Application Insights), then delete the V123 row from flyway_schema_history.
DELETE FROM acl_menu_items WHERE menu_key = 'insights';
DELETE FROM acl_user_permissions WHERE permission_code IN (SELECT code FROM acl_permissions WHERE module LIKE 'insights%');
DELETE FROM acl_role_permissions WHERE permission_code IN (SELECT code FROM acl_permissions WHERE module LIKE 'insights%');
DELETE FROM acl_institute_permissions WHERE permission_code IN (SELECT code FROM acl_permissions WHERE module LIKE 'insights%');
DELETE FROM acl_template_permissions WHERE permission_code IN (SELECT code FROM acl_permissions WHERE module LIKE 'insights%');
DELETE FROM acl_permissions WHERE module LIKE 'insights%';
DROP TABLE IF EXISTS insight_risk_rule;
DROP FUNCTION IF EXISTS insight_ts(TEXT);
