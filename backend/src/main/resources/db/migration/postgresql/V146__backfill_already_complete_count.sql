-- Backfill counts (Data Warehouse Task 7). A stock whose range was already complete was counted
-- as "saved", so a run that downloaded nothing reported thousands of successes. It now has its own
-- count; "successful_instruments" means stocks that were actually updated.
ALTER TABLE dhan_historical_jobs  ADD COLUMN IF NOT EXISTS already_complete_instruments INTEGER NOT NULL DEFAULT 0;
ALTER TABLE dhan_backfill_batches ADD COLUMN IF NOT EXISTS already_complete_instruments INTEGER NOT NULL DEFAULT 0;
