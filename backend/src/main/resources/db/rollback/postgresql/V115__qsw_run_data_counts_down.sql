-- Undoes V115__qsw_run_data_counts.sql. Flyway does not run this: it is run by hand, after a backup.
--   psql -v ON_ERROR_STOP=1 -d traderakshak -f V115__qsw_run_data_counts_down.sql
-- Then: DELETE FROM flyway_schema_history WHERE version = '115';
BEGIN;
ALTER TABLE qsw_run DROP COLUMN IF EXISTS skipped_missing;
ALTER TABLE qsw_run DROP COLUMN IF EXISTS no_history;
COMMIT;
