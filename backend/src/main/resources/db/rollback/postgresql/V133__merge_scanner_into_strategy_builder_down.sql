-- Undo V133: put the two menu rows back exactly as V131/V132 left them.
INSERT INTO acl_menu_items (menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order) VALUES
    ('scanner',        NULL, 'Screening & Strategy', 'Scanner',       '/scanner',  'M4 5h16M7 12h10M10 19h4', 'scanner.view', TRUE, 300),
    ('stock_screener', NULL, 'Screening & Strategy', 'Stock Screener', '/screener', 'M4 5h16M7 12h10M10 19h4', 'scanner.view', TRUE, 350)
ON CONFLICT (menu_key) DO NOTHING;
