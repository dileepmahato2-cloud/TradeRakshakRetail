-- Stock Upload & Performance (2026-12-22): the Stock Upload menu item becomes a parent with three
-- pages. A menu row with children opens its list instead of navigating, so each page is a child.
-- Same permission as before (stock_upload.view); nothing else in the menu changes.
UPDATE acl_menu_items SET label = 'Stock Upload & Performance' WHERE menu_key = 'stock_upload';

INSERT INTO acl_menu_items (menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order) VALUES
    ('stock_upload_page',   'stock_upload', 'Screening & Strategy', 'Upload Stock',           '/stock-tracker/upload',   NULL, 'stock_upload.view', TRUE, 331),
    ('stock_eligible_page', 'stock_upload', 'Screening & Strategy', 'Eligible Stocks',        '/stock-tracker/eligible', NULL, 'stock_upload.view', TRUE, 332),
    ('stock_top5_page',     'stock_upload', 'Screening & Strategy', 'Top 5 Qualified Stocks', '/stock-tracker/top5',     NULL, 'stock_upload.view', TRUE, 333)
ON CONFLICT (menu_key) DO NOTHING;

-- SMA 50 in Eligible Stocks - Qualified (same day): the stored record of each session keeps the
-- two figures and the verdict. Days recorded before this stay NULL - SMA 50 was not a rule then.
ALTER TABLE eligible_stock_qualification ADD COLUMN IF NOT EXISTS sma_50 DOUBLE PRECISION;
ALTER TABLE eligible_stock_qualification ADD COLUMN IF NOT EXISTS price_vs_sma50_pct DOUBLE PRECISION;
ALTER TABLE eligible_stock_qualification ADD COLUMN IF NOT EXISTS sma50_condition_status VARCHAR(20);
