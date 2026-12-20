-- Five screens that already exist as routes but had no menu row, plus one approved rename.
--
-- Each row reuses a permission that already exists and already gates the nearest screen, so
-- nobody gains access they did not have: whoever can open Scanner can open the Screener,
-- whoever can open Market Health Checkup can open Sector Performance and Historical Analysis,
-- whoever can open Trading can open the Watchlist and Paper Trading. No new permission is
-- created, so there is no new grant to decide and nothing defaults to "everyone".
--
-- Three of these routes carried no client guard at all. app.routes.ts now names the same
-- permission on each, so the menu and the route agree instead of the menu merely hiding a URL
-- that still opened. The real gate is unchanged either way: access/endpoints.txt guards the APIs.
--
-- Two screens the brief asks for are deliberately NOT added:
--   Market Overview - no such screen. /market-breadth already loads MarketIntelComponent, so
--                     "Market Overview" and "Market Health Checkup" would be one page twice.
--   Performance     - /portfolio and /paper load the same PortfolioComponent. Only one row is
--                     added, as Paper Trading; a second would be the same screen under two names.
--
-- Reversible: db/rollback/postgresql/V132__menu_additions_down.sql.

INSERT INTO acl_menu_items (menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order) VALUES
    ('sector_performance', NULL, 'Market Intelligence',  'Sector Performance',  '/sector-intelligence', 'M3 3h7v9H3zM14 3h7v5h-7zM14 12h7v9h-7zM3 16h7v5H3z',      'tracker.view',  TRUE, 250),
    ('historical',         NULL, 'Market Intelligence',  'Historical Analysis', '/stock-ranking',       'M3 17l6-6 4 4 8-8M3 21h18',                               'tracker.view',  TRUE, 260),
    ('stock_screener',     NULL, 'Screening & Strategy', 'Stock Screener',      '/screener',            'M4 5h16M7 12h10M10 19h4',                                 'scanner.view',  TRUE, 350),
    ('watchlist',          NULL, 'My Trading',           'Watchlist',           '/watchlist',           'M12 5c-5 0-9 7-9 7s4 7 9 7 9-7 9-7-4-7-9-7zM12 9a3 3 0 100 6 3 3 0 000-6z', 'trading.view', TRUE, 560),
    ('paper_trading',      NULL, 'My Trading',           'Paper Trading',       '/paper',               'M8 4h8a2 2 0 012 2v14l-6-3-6 3V6a2 2 0 012-2z',           'trading.view',  TRUE, 570)
ON CONFLICT (menu_key) DO NOTHING;

-- Approved rename: rule 1 of the brief forbids the words "Buy" and "Sell" on any screen,
-- and this label carried both. The route, the permission and the behaviour are untouched.
UPDATE acl_menu_items  SET label        = 'Auto Trade' WHERE menu_key = 'auto_trade' AND label        = 'Auto Buy & Sell';
UPDATE acl_permissions SET module_label = 'Auto Trade' WHERE module   = 'auto_trade' AND module_label = 'Auto Buy & Sell';
