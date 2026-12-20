-- Undo V129. Removes scan alerts and their sent history, the hearts, and the columns scan alerts added.
DELETE FROM chart_alert WHERE kind = 'scan';
DROP INDEX IF EXISTS idx_chart_alert_scan_ref;
ALTER TABLE chart_alert DROP CONSTRAINT IF EXISTS chart_alert_scan_schedule_check;
ALTER TABLE chart_alert DROP COLUMN IF EXISTS universe;
ALTER TABLE chart_alert DROP COLUMN IF EXISTS symbols;
ALTER TABLE chart_alert DROP COLUMN IF EXISTS schedule;
ALTER TABLE chart_alert DROP COLUMN IF EXISTS run_at;
ALTER TABLE chart_alert DROP COLUMN IF EXISTS delay_seconds;
ALTER TABLE chart_alert DROP COLUMN IF EXISTS last_run_at;
ALTER TABLE chart_alert DROP COLUMN IF EXISTS last_status;
ALTER TABLE chart_alert DROP CONSTRAINT IF EXISTS chart_alert_timeframe_check;
ALTER TABLE chart_alert ADD CONSTRAINT chart_alert_timeframe_check CHECK (timeframe IN ('15m', '1H', '1D', '1W'));
ALTER TABLE chart_alert DROP CONSTRAINT IF EXISTS chart_alert_kind_check;
ALTER TABLE chart_alert ADD CONSTRAINT chart_alert_kind_check CHECK (kind IN ('rule', 'strategy', 'condition'));
DROP TABLE IF EXISTS rule_strategy_like;
DELETE FROM flyway_schema_history WHERE version = '129';
