-- Employees (STAFF) get real trading by default (2026-12-18, owner's choice).
--
-- The Employee role gets the Trading page (paper and real), Real orders and Broker connection, so an
-- Employee can connect a broker and place an order. Auto Buy & Sell stays with Admins. Every real order
-- still passes the pre-trade gate, needs a verified trading-enabled broker and stops at the kill switch.
-- A login-level "deny" set on the Permissions screen still wins over this role grant.
INSERT INTO acl_role_permissions (role_code, permission_code)
SELECT 'STAFF', code FROM acl_permissions
WHERE module IN ('trading', 'real_trading', 'broker')
ON CONFLICT DO NOTHING;
