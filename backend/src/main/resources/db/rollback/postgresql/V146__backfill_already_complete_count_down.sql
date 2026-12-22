-- Reverses V146__backfill_already_complete_count.sql.
ALTER TABLE dhan_historical_jobs  DROP COLUMN IF EXISTS already_complete_instruments;
ALTER TABLE dhan_backfill_batches DROP COLUMN IF EXISTS already_complete_instruments;
DELETE FROM flyway_schema_history WHERE version = '146';
