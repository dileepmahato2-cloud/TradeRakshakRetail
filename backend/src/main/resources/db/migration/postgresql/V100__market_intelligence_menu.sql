-- The Stock Tracker Dashboard menu entry has opened the Market Intelligence dashboard since the
-- 15-16 Dec 2026 rebuild (/market-breadth). Give the menu and the permission module the new name.
-- Labels only: menu_key, route and permission codes stay the same, so grants are untouched.
UPDATE acl_menu_items SET label = 'Market Intelligence' WHERE menu_key = 'tracker' AND label = 'Stock Tracker Dashboard';
UPDATE acl_permissions SET module_label = 'Market Intelligence' WHERE module = 'tracker' AND module_label = 'Stock Tracker Dashboard';
