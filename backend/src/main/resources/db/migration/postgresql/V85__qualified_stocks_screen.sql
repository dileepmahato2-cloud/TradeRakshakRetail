-- Phase 3: the Qualified Stocks screen (tables: V81) and the days that were stored before it.

INSERT INTO acl_permissions (code, module, module_label, function, admin_only, sort_order) VALUES
    ('qualified_stocks.view',   'qualified_stocks', 'Qualified Stocks', 'view',   FALSE, 15),
    ('qualified_stocks.export', 'qualified_stocks', 'Qualified Stocks', 'export', FALSE, 17)
ON CONFLICT (code) DO NOTHING;
INSERT INTO acl_role_permissions (role_code, permission_code) VALUES
    ('ADMIN', 'qualified_stocks.view'), ('ADMIN', 'qualified_stocks.export'),
    ('RETAIL', 'qualified_stocks.view'), ('RETAIL', 'qualified_stocks.export')
ON CONFLICT DO NOTHING;
INSERT INTO acl_menu_items (menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order) VALUES
    ('qualified_stocks', NULL, 'Market Analytics', 'Qualified Stocks', '/qualified-stocks', 'M9 12l2 2 4-5M5 3h14v18H5zM9 17h6', 'qualified_stocks.view', TRUE, 12)
ON CONFLICT (menu_key) DO NOTHING;

-- RSI 45 kept its 3:15 PM lists from the start. Copy the stored days as they are; a day whose prices
-- were from another day is left out, and nothing is worked out again. The other lists kept no such history.
CREATE TEMP TABLE rsi_days ON COMMIT DROP AS
SELECT trade_date::date AS day, CASE WHEN COALESCE(strategy_key, 'STOCH') = 'STOCH' THEN 1 ELSE 2 END AS list_id,
       COALESCE(strategy_key, 'STOCH') AS strategy, COUNT(*) AS stored, MAX(qualifying_count) AS total,
       COALESCE(MIN(CASE WHEN finalized_at ~ '^\d{4}-\d\d-\d\d[ T]\d\d:\d\d:\d\d' THEN replace(left(finalized_at, 19), 'T', ' ')::timestamp END),
                trade_date::date + TIME '15:15') AS at
FROM volbreakout_shortlist
WHERE user_id = 1 AND institution_id = 1 AND trade_date ~ '^\d{4}-\d\d-\d\d$' AND COALESCE(strategy_key, 'STOCH') IN ('STOCH', 'VOLUME')
GROUP BY trade_date, COALESCE(strategy_key, 'STOCH')
HAVING bool_and(price_as_of IS NULL OR left(price_as_of, 10) = trade_date);
DELETE FROM rsi_days d USING qualified_runs r WHERE r.run_date = d.day AND r.list_id = d.list_id;

INSERT INTO qualified_runs (run_date, list_id, status, recorded_at, stored_count, qualified_total, note)
SELECT day, list_id, CASE WHEN at > day + TIME '15:30' THEN 'LATE' ELSE 'DONE' END, now(), stored, total, 'Copied from the stored 3:15 PM list.'
FROM rsi_days;
INSERT INTO qualified_stocks (qualified_date, qualified_at, symbol, stock_name, sector, source_type, logic_id, rank_no, price, prev_close,
                              change_pct, volume, signal_label, admin_detail, origin)
SELECT d.day, d.at AT TIME ZONE 'Asia/Kolkata', s.symbol, NULLIF(trim(t.company_name), ''), s.sector, 'SYSTEM', d.list_id, s.rank, s.close_price, s.previous_close,
       CASE WHEN s.previous_close > 0 THEN round(((s.close_price - s.previous_close) / s.previous_close * 100)::numeric, 2) END,
       s.day_volume, 'BUY',
       jsonb_strip_nulls(jsonb_build_object('base_price', s.base_price, 'volume_ratio', s.volume_ratio, 'avg20_volume', s.avg20_volume,
           'rsi14', s.rsi14, 'stoch_k', s.stoch_k, 'stoch_d', s.stoch_d, 'atr_pct', s.atr_pct)), 'BACKFILL'
FROM rsi_days d
JOIN volbreakout_shortlist s ON s.trade_date = d.day::text AND COALESCE(s.strategy_key, 'STOCH') = d.strategy AND s.user_id = 1 AND s.institution_id = 1
LEFT JOIN (SELECT DISTINCT ON (upper(trim(symbol))) upper(trim(symbol)) AS symbol, company_name FROM tracked_stocks
           ORDER BY upper(trim(symbol)), id) t ON t.symbol = upper(trim(s.symbol))
ON CONFLICT DO NOTHING;
