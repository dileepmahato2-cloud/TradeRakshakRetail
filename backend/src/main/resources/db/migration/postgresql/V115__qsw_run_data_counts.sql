-- A Qualified Stocks run now says how many stocks it could not fully judge:
--   skipped_missing: did not qualify while a rule they needed had an empty or non-numeric value
--   no_history:      a "crosses above / below" rule had no value for them in the previous upload
-- Runs made before this have no such count; 0 is shown for them.
ALTER TABLE qsw_run ADD COLUMN IF NOT EXISTS skipped_missing INT NOT NULL DEFAULT 0;
ALTER TABLE qsw_run ADD COLUMN IF NOT EXISTS no_history INT NOT NULL DEFAULT 0;
