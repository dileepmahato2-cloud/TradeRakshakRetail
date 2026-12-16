-- Revamp re-skin (UI prototype): every role opens on Home, administrators included.
-- The Home page already existed for non-administrators as "Dashboard" (/home, dashboard.view);
-- this renames it, puts it first in its own section, and shows it to administrators as well.
UPDATE acl_menu_items
   SET label = 'Home', section = 'Home', sort_order = 0, for_admin = TRUE
 WHERE menu_key = 'home';

UPDATE acl_permissions SET module_label = 'Home' WHERE code = 'dashboard.view';

INSERT INTO acl_role_permissions (role_code, permission_code) VALUES
    ('ADMIN', 'dashboard.view')   -- the Super Admin holds every permission without rows
ON CONFLICT DO NOTHING;

-- Settings was ordered by Notifications (5), which tied with the old Dashboard entry, so the whole
-- Settings group could come straight after Home. Its two Phase 6 entries go next to Profile (190).
UPDATE acl_menu_items SET sort_order = 185 WHERE menu_key = 'notifications';
UPDATE acl_menu_items SET sort_order = 186 WHERE menu_key = 'my_requests';
