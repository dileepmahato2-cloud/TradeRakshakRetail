-- Undo V143 (market capitalisation). Run by hand, then delete V143's row from flyway_schema_history.
-- Drops only what V143 added; market_segment keeps every row and every original column.
BEGIN;
DROP TABLE IF EXISTS mcap_backfill_job;
DROP TABLE IF EXISTS mcap_validation;
DROP TABLE IF EXISTS mcap_ranking;
DROP TABLE IF EXISTS mcap_daily;
DROP TABLE IF EXISTS mcap_run;
DROP TABLE IF EXISTS mcap_source_file;
DELETE FROM application_settings WHERE setting_key LIKE 'mcap.%';
ALTER TABLE market_segment DROP COLUMN IF EXISTS mcap_test_passed_at;
ALTER TABLE market_segment DROP COLUMN IF EXISTS mcap_validation_source;
ALTER TABLE market_segment DROP COLUMN IF EXISTS mcap_reader;
DELETE FROM flyway_schema_history WHERE version = '143';
COMMIT;
