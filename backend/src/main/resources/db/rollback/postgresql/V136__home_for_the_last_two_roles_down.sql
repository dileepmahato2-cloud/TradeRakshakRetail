-- Undo V136. Employee and Distributor lose the Home menu row and land on their first menu item
-- again, which is where they landed before V136.
DELETE FROM acl_role_permissions
 WHERE permission_code = 'dashboard.view'
   AND role_code IN ('STAFF', 'DISTRIBUTOR');
