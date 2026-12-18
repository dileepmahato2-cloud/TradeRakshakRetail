-- Undo V121 by hand only. The removed grants are not restored automatically: give them again on the
-- Permissions screen (only after PermissionService.REAL_TRADING_MODULES is changed back, otherwise
-- the server refuses them). Then delete the V121 row from flyway_schema_history.
SELECT 'V121 removed real-trading grants from non-company roles; re-grant by hand if this is reverted.' AS note;
