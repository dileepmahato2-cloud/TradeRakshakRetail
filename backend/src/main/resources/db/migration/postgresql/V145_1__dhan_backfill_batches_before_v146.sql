-- dhan_backfill_batches was only ever created by SymbolSchemaGuard, which runs after Flyway. On a
-- brand-new database (a fresh test server) V146 then failed with "relation does not exist" and the
-- app never started. This creates it first, with the guard's own definition. On a database that
-- already has it (every existing install) it does nothing; out-of-order lets those apply it late.
CREATE TABLE IF NOT EXISTS dhan_backfill_batches (
    id BIGSERIAL PRIMARY KEY, job_id BIGINT NOT NULL, batch_index INTEGER DEFAULT 0,
    month_label TEXT, from_date TEXT, to_date TEXT, status VARCHAR(30) DEFAULT 'pending',
    total_instruments INTEGER DEFAULT 0, processed_instruments INTEGER DEFAULT 0,
    imported_candles INTEGER DEFAULT 0, failed_instruments INTEGER DEFAULT 0,
    skipped_instruments INTEGER DEFAULT 0, successful_instruments INTEGER DEFAULT 0,
    error_message TEXT, started_at TEXT, completed_at TEXT, created_at TEXT);
CREATE INDEX IF NOT EXISTS idx_dbb_job ON dhan_backfill_batches (job_id, batch_index);
CREATE INDEX IF NOT EXISTS idx_dbb_status ON dhan_backfill_batches (job_id, status);
