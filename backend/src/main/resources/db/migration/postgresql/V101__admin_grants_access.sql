-- Admins may give and remove access (owner's decision, 2026-12-16). Until now only the Super Admin could.
-- The Admin role gets the three rights that hand out access: role and login permissions, institute limits,
-- and employee templates. The Super Admin can untick any of them again on the Permissions screen.
-- What an Admin can give is still limited in PermissionService: only what the Admin holds, never the
-- Super Admin or Admin roles or logins, never permissions.edit itself.
INSERT INTO acl_role_permissions (role_code, permission_code, updated_at)
SELECT 'ADMIN', p.code, now()
FROM acl_permissions p
WHERE p.code IN ('permissions.edit', 'institute_ceiling.view', 'institute_ceiling.edit',
                 'employee_templates.view', 'employee_templates.edit', 'employee_templates.assign')
ON CONFLICT (role_code, permission_code) DO NOTHING;

-- "Administrators only" no longer stops a function reaching other roles; it now only marks the functions
-- that open administrator screens. Say so where the Permissions screen shows it.
COMMENT ON COLUMN acl_permissions.admin_only IS
  'Opens an administrator screen. Any role or login may be given it; changing permissions stays with Super Admin and Admin.';
