-- Real trading for company logins only (2026-12-18).
--
-- Real orders, broker connections and Auto Buy & Sell stay with the Super Admin, Admins and Employees
-- (STAFF). Retail, Training Institute, Facilitator, Student and Distributor logins keep paper trading.
-- PermissionService refuses these grants for other roles from now on and ignores any that remain;
-- this removes the stored ones so the Permissions screen shows the truth. Saved broker details are
-- not deleted (they are the user's), they are simply no longer reachable or usable for orders.

DELETE FROM acl_role_permissions
WHERE role_code NOT IN ('SUPER_ADMIN', 'ADMIN', 'STAFF')
  AND permission_code IN (SELECT code FROM acl_permissions WHERE module IN ('real_trading', 'broker', 'auto_trade'));

DELETE FROM acl_user_permissions p
USING users u
WHERE u.id = p.user_id
  AND COALESCE(u.role_code, 'STAFF') NOT IN ('SUPER_ADMIN', 'ADMIN', 'STAFF')
  AND p.allowed
  AND p.permission_code IN (SELECT code FROM acl_permissions WHERE module IN ('real_trading', 'broker', 'auto_trade'));

DELETE FROM acl_institute_permissions
WHERE permission_code IN (SELECT code FROM acl_permissions WHERE module IN ('real_trading', 'broker', 'auto_trade'));

UPDATE user_trading_permissions t
SET real_trading_enabled = 0
FROM users u
WHERE u.id = t.user_id
  AND COALESCE(u.role_code, 'STAFF') NOT IN ('SUPER_ADMIN', 'ADMIN', 'STAFF')
  AND t.real_trading_enabled = 1;
