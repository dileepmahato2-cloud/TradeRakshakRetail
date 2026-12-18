-- Undo V122: take real trading back from the Employee role, then delete the V122 row from flyway_schema_history.
DELETE FROM acl_role_permissions
WHERE role_code = 'STAFF'
  AND permission_code IN (SELECT code FROM acl_permissions WHERE module IN ('trading', 'real_trading', 'broker'));
