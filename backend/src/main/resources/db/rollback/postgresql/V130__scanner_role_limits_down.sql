-- Undo V130 (the Scanner role limits). The V126 columns stay.
ALTER TABLE rule_role_limits
    DROP COLUMN IF EXISTS max_stocks_per_scan,
    DROP COLUMN IF EXISTS min_seconds_between_scans,
    DROP COLUMN IF EXISTS max_scan_alerts,
    DROP COLUMN IF EXISTS allowed_timeframes,
    DROP COLUMN IF EXISTS allowed_segments,
    DROP COLUMN IF EXISTS backtest_days_intraday,
    DROP COLUMN IF EXISTS backtest_days_daily;
DELETE FROM acl_menu_items WHERE menu_key = 'scanner_settings';
DELETE FROM flyway_schema_history WHERE version = '130';
