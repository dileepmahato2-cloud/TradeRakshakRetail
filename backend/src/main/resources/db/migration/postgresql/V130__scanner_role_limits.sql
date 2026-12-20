-- Scanner Phase 4: limits per role that the Super Admin sets for the Scanner, checked by the server on every
-- scan, backtest and alert. Nothing is dropped; the three V126 limits keep their meaning.
--
--   max_stocks_per_scan        stocks one scan or backtest may read
--   min_seconds_between_scans  run frequency: the shortest gap between one person's scans (0 = no wait)
--   max_scan_alerts            scan alerts switched on at once
--   allowed_timeframes         comma list of timeframe codes this role may use; NULL = every one with data
--   allowed_segments           comma list of CASH / FUTURES; NULL = both
--   backtest_days_intraday     longest backtest range on intraday candles (days)
--   backtest_days_daily        longest backtest range on daily or longer candles (days)

ALTER TABLE rule_role_limits
    ADD COLUMN IF NOT EXISTS max_stocks_per_scan       INT  NOT NULL DEFAULT 500  CHECK (max_stocks_per_scan BETWEEN 1 AND 2000),
    ADD COLUMN IF NOT EXISTS min_seconds_between_scans INT  NOT NULL DEFAULT 0    CHECK (min_seconds_between_scans BETWEEN 0 AND 3600),
    ADD COLUMN IF NOT EXISTS max_scan_alerts           INT  NOT NULL DEFAULT 5    CHECK (max_scan_alerts BETWEEN 0 AND 50),
    ADD COLUMN IF NOT EXISTS allowed_timeframes        TEXT          CHECK (allowed_timeframes IS NULL OR allowed_timeframes ~ '^[0-9A-Za-z]{2,4}(,[0-9A-Za-z]{2,4}){0,40}$'),
    ADD COLUMN IF NOT EXISTS allowed_segments          TEXT          CHECK (allowed_segments IS NULL OR allowed_segments IN ('CASH', 'FUTURES', 'CASH,FUTURES')),
    ADD COLUMN IF NOT EXISTS backtest_days_intraday    INT  NOT NULL DEFAULT 60   CHECK (backtest_days_intraday BETWEEN 1 AND 60),
    ADD COLUMN IF NOT EXISTS backtest_days_daily       INT  NOT NULL DEFAULT 1096 CHECK (backtest_days_daily BETWEEN 1 AND 1096);

-- Starting values: learners get a short wait between scans and fewer alerts; staff and admins keep the most.
UPDATE rule_role_limits SET min_seconds_between_scans = 10, max_scan_alerts = 3 WHERE role_code = 'STUDENT';
UPDATE rule_role_limits SET min_seconds_between_scans = 5 WHERE role_code IN ('RETAIL', 'DISTRIBUTOR');
UPDATE rule_role_limits SET max_scan_alerts = 20, max_stocks_per_scan = 2000 WHERE role_code = 'SUPER_ADMIN';

-- The Scanner settings screen (/scanner-settings): timeframes, these limits and the Data quality panel.
-- Super Admin only (the server refuses everyone else); same permission as the role-limit addresses.
INSERT INTO acl_menu_items (menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order) VALUES
    ('scanner_settings', NULL, 'Administration', 'Scanner settings', '/scanner-settings',
     'M4 21v-7M4 10V3M12 21v-9M12 8V3M20 21v-5M20 12V3M1 14h6M9 8h6M17 16h6',
     'permissions.view', TRUE, 170)
ON CONFLICT (menu_key) DO NOTHING;
