-- Undoes V139. The stub screens then return to being administrator-only by the
-- other_tools.view fallback, which is where they were before.
DELETE FROM feature_configs      WHERE feature_key = 'dev_preview_screens';
DELETE FROM acl_role_permissions WHERE permission_code = 'dev.view';
DELETE FROM acl_permissions      WHERE code = 'dev.view';
