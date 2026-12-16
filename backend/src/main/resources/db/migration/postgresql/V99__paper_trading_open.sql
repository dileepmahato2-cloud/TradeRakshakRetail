-- Paper trading opened further (2026-12-16).
--
-- 1. Strategy Builder paper sessions for institute logins run on delayed prices. The session records the
--    scope it was started in; SbPaper reads candles only up to the institute as-of session for INSTITUTE.
ALTER TABLE paper_session
    ADD COLUMN data_scope TEXT NOT NULL DEFAULT 'PLATFORM' CHECK (data_scope IN ('PLATFORM', 'INSTITUTE'));

-- 2. The Paper Portfolio page (/portfolio) for every login that may paper trade (trading.view):
--    Retail at the price they enter, students at the 30-day delayed close set on the server.
INSERT INTO acl_menu_items (menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order)
SELECT 'paper_portfolio', NULL, 'Market Analytics', 'Paper Portfolio', '/portfolio', icon, 'trading.view', TRUE, 31
FROM acl_menu_items WHERE menu_key = 'trading'
ON CONFLICT (menu_key) DO NOTHING;
