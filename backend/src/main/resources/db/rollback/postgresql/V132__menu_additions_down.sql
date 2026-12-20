-- Undo V132: remove the five added rows and put the Auto Trade label back.
DELETE FROM acl_menu_items WHERE menu_key IN
    ('sector_performance', 'historical', 'stock_screener', 'watchlist', 'paper_trading');

UPDATE acl_menu_items  SET label        = 'Auto Buy & Sell' WHERE menu_key = 'auto_trade' AND label        = 'Auto Trade';
UPDATE acl_permissions SET module_label = 'Auto Buy & Sell' WHERE module   = 'auto_trade' AND module_label = 'Auto Trade';
