-- Undo V138. Removes only what V138 added.
DELETE FROM acl_menu_items WHERE menu_key IN ('portfolio_allocation', 'portfolio_returns');
DELETE FROM acl_role_permissions WHERE permission_code = 'portfolio.view';
DELETE FROM acl_permissions WHERE code = 'portfolio.view';
