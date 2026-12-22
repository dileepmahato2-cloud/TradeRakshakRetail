-- Undo V144: back to the single Stock Upload menu item.
DELETE FROM acl_menu_items WHERE menu_key IN ('stock_upload_page', 'stock_eligible_page', 'stock_top5_page');
UPDATE acl_menu_items SET label = 'Stock Upload' WHERE menu_key = 'stock_upload';
ALTER TABLE eligible_stock_qualification DROP COLUMN IF EXISTS sma50_condition_status;
ALTER TABLE eligible_stock_qualification DROP COLUMN IF EXISTS price_vs_sma50_pct;
ALTER TABLE eligible_stock_qualification DROP COLUMN IF EXISTS sma_50;
DELETE FROM flyway_schema_history WHERE version = '144';
