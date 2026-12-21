-- Quarantines the ten stub screens: the ones whose whole body is a raw JSON dump.
-- See docs/enhancement/stub-screens.md for what each is and what it exposes.
--
-- The brief asked for a permission key named "dev.stubScreens". acl_permissions will not hold it:
--     function TEXT NOT NULL CHECK (function IN ('view','create','edit','delete','export'))
--     CHECK (code = module || '.' || function)
-- so the code must be module.function with the function from that fixed list. "dev.view" is the
-- nearest key the schema allows. The CHECK is a deliberate guard - it is what stops a permission
-- being invented that the Permissions screen cannot group or revoke - so it was not relaxed to fit
-- a name.

INSERT INTO acl_permissions (code, module, module_label, function, admin_only, sort_order) VALUES
    ('dev.view', 'dev', 'Developer preview screens', 'view', TRUE, 990)
ON CONFLICT (code) DO NOTHING;

-- Super Admin only, as asked. Not ADMIN: V82 grants ADMIN every permission except
-- permissions.edit, so this is inserted for SUPER_ADMIN alone and ADMIN is left out on purpose.
-- Anyone else is refused the screens and sees "This screen is not available".
INSERT INTO acl_role_permissions (role_code, permission_code) VALUES
    ('SUPER_ADMIN', 'dev.view')
ON CONFLICT (role_code, permission_code) DO NOTHING;

-- The switch, off. feature_configs is the store the existing /admin/features screen already reads
-- and writes, so this needs no new screen: is_enabled = 0 means off everywhere until someone turns
-- it on deliberately.
INSERT INTO feature_configs (feature_key, feature_name, feature_group, is_enabled, blocked_message, allowed_roles)
VALUES ('dev_preview_screens', 'Developer preview screens', 'admin', 0,
        'Developer preview screens are switched off.', 'SUPER_ADMIN')
ON CONFLICT (feature_key) DO NOTHING;
