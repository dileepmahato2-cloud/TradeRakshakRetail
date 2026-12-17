-- The old Strategy Builder screens are removed (owner's decision, 2026-12-17): the Chartink-style
-- scanner, the canvas, the classic hub and the Strategy Tester. /strategy-builder always opens the
-- new Strategy Builder, so its on/off switch goes, and so does the Strategy Tester menu entry.
-- Saved scanner strategies, backtest results and the old /api/strategy-builder endpoints are kept:
-- no data is deleted. The strategy_tester.* permissions stay because those endpoints still use them.
DELETE FROM application_settings WHERE setting_key = 'feature.strategy_builder_v2';
DELETE FROM acl_menu_items WHERE menu_key = 'strategy_tester';
