-- Scanner Phase 3: hearts on shared scans, and alerts that run a saved scan on a schedule.
--
-- Scan alerts reuse the alert tables of the Chart (chart_alert, one row per alert; chart_alert_sent, one row
-- per alert, stock and candle, so a stock is reported once per candle and timeframe and never twice). A scan
-- alert is kind 'scan' with ref_id = rule_strategy.id. Its timeframe is the scan's shortest timeframe, any
-- width the registry offers, so the fixed timeframe list of the Chart alerts no longer fits every row.

-- One heart per person and saved scan. Only people who may see a scan can give it one (checked on the server).
CREATE TABLE IF NOT EXISTS rule_strategy_like (
    strategy_id  BIGINT      NOT NULL REFERENCES rule_strategy(id) ON DELETE CASCADE,
    user_id      BIGINT      NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (strategy_id, user_id)
);

ALTER TABLE chart_alert DROP CONSTRAINT IF EXISTS chart_alert_kind_check;
ALTER TABLE chart_alert ADD CONSTRAINT chart_alert_kind_check CHECK (kind IN ('rule', 'strategy', 'condition', 'scan'));

-- Chart alerts keep their four timeframes; a scan alert may use any width the engine accepts.
ALTER TABLE chart_alert DROP CONSTRAINT IF EXISTS chart_alert_timeframe_check;
ALTER TABLE chart_alert ADD CONSTRAINT chart_alert_timeframe_check CHECK (
    (kind <> 'scan' AND timeframe IN ('15m', '1H', '1D', '1W'))
    OR (kind = 'scan' AND timeframe ~ '^([1-9][0-9]{0,2}m|[1-6]h|1D|1W|1M)$'));

-- What a scan alert checks and when. NULL for the Chart's alerts.
ALTER TABLE chart_alert ADD COLUMN IF NOT EXISTS universe      TEXT;
ALTER TABLE chart_alert ADD COLUMN IF NOT EXISTS symbols       JSONB;
-- CANDLE: after each closed candle of its timeframe (plus delay_seconds); DAILY: once a trading day at run_at (IST).
ALTER TABLE chart_alert ADD COLUMN IF NOT EXISTS schedule      TEXT;
ALTER TABLE chart_alert ADD COLUMN IF NOT EXISTS run_at        TIME;
ALTER TABLE chart_alert ADD COLUMN IF NOT EXISTS delay_seconds INTEGER;
ALTER TABLE chart_alert ADD COLUMN IF NOT EXISTS last_run_at   TIMESTAMPTZ;
ALTER TABLE chart_alert ADD COLUMN IF NOT EXISTS last_status   TEXT;
ALTER TABLE chart_alert DROP CONSTRAINT IF EXISTS chart_alert_scan_schedule_check;
ALTER TABLE chart_alert ADD CONSTRAINT chart_alert_scan_schedule_check CHECK (
    kind <> 'scan' OR (
        universe IS NOT NULL
        AND schedule IN ('CANDLE', 'DAILY')
        AND (schedule <> 'DAILY' OR run_at IS NOT NULL)
        AND COALESCE(delay_seconds, 0) BETWEEN 0 AND 600));

CREATE INDEX IF NOT EXISTS idx_chart_alert_scan_ref ON chart_alert (ref_id) WHERE kind = 'scan';
