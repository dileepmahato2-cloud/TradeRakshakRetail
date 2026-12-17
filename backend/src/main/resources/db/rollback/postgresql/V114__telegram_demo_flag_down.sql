-- Undoes V114__telegram_demo_flag.sql. Flyway does not run this: it is run by hand, after a backup.
--   psql -v ON_ERROR_STOP=1 -d traderakshak -f V114__telegram_demo_flag_down.sql
-- Then: DELETE FROM flyway_schema_history WHERE version = '114';
BEGIN;
ALTER TABLE notification_delivery_log DROP COLUMN IF EXISTS demo;
COMMIT;
