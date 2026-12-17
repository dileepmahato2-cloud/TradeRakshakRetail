-- Undoes V113__qualified_stocks_workbench.sql. Flyway does not run this: it is run by hand, after a
-- backup, and it DELETES every uploaded file, strategy and run of Qualified Stocks.
--   psql -v ON_ERROR_STOP=1 -d traderakshak -f V113__qualified_stocks_workbench_down.sql
-- Then: DELETE FROM flyway_schema_history WHERE version = '113';
BEGIN;
DELETE FROM acl_user_permissions WHERE permission_code IN ('qs_upload.create', 'qs_run.create',
    'qs_strategy.edit', 'qs_alert.create', 'qs_others.view');
DELETE FROM acl_institute_permissions WHERE permission_code IN ('qs_upload.create', 'qs_run.create',
    'qs_strategy.edit', 'qs_alert.create', 'qs_others.view');
DELETE FROM acl_template_permissions WHERE permission_code IN ('qs_upload.create', 'qs_run.create',
    'qs_strategy.edit', 'qs_alert.create', 'qs_others.view');
DELETE FROM acl_role_permissions WHERE permission_code IN ('qs_upload.create', 'qs_run.create',
    'qs_strategy.edit', 'qs_alert.create', 'qs_others.view');
DELETE FROM acl_role_permissions WHERE role_code IN ('DISTRIBUTOR', 'STUDENT', 'FACILITATOR', 'INSTITUTE')
   AND permission_code IN ('qualified_stocks.view', 'qualified_stocks.export');
DELETE FROM acl_permissions WHERE code IN ('qs_upload.create', 'qs_run.create',
    'qs_strategy.edit', 'qs_alert.create', 'qs_others.view');
DROP TABLE IF EXISTS telegram_institute_channel;
ALTER TABLE telegram_alert_settings DROP COLUMN IF EXISTS live_on;
ALTER TABLE notification_delivery_log DROP COLUMN IF EXISTS telegram_target;
ALTER TABLE notification_delivery_log DROP COLUMN IF EXISTS institute_id;
DROP TABLE IF EXISTS qsw_run;
DROP TABLE IF EXISTS qsw_strategy;
DROP TABLE IF EXISTS qsw_row;
DROP TABLE IF EXISTS qsw_upload;
COMMIT;
