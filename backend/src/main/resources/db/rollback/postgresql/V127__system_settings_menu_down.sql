-- Undo V127, then delete the V127 row from flyway_schema_history. The screen itself stays reachable by address.
DELETE FROM acl_menu_items WHERE menu_key = 'system_settings';
