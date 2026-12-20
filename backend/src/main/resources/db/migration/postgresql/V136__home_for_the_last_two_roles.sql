-- Phase 4: the role dashboard, for the two roles that never got one.
--
-- V103 set out that "every role opens on Home, administrators included", and the Home page is built
-- for exactly that: every block on it is behind the permission it needs, so one page serves a
-- Student, a Retail login and a Super Admin without six copies of it existing.
--
-- Two roles were left out. V82 granted the dashboard module to RETAIL, STUDENT, INSTITUTE and
-- FACILITATOR, and V103 added ADMIN. STAFF (Employee) was seeded with 'profile' alone, and
-- DISTRIBUTOR was not in that list at all - it was added as a role later and granted things one
-- migration at a time, never this. So those two had no Home: no menu row for it, and homeGuard sent
-- them to whatever happened to be their first menu item instead.
--
-- That also made their landing page depend on sort_order, which V131 has just rewritten. After this
-- they match /home by name, as every other role already does, so the order cannot move them again.
--
-- This opens no screen and no figure that was closed:
--   * the /home ROUTE is already perm: '' - any login could always open it by typing the address;
--   * /api/home/summary decides its own scope from the account (platform / institute / own), so an
--     Employee sees their own figures and a Distributor theirs, not the platform's;
--   * dashboard.view guards nothing else. It appears once in endpoints.txt, for that one address.
--
-- Additive, and reversible: db/rollback/postgresql/V136__home_for_the_last_two_roles_down.sql.

INSERT INTO acl_role_permissions (role_code, permission_code) VALUES
    ('STAFF',       'dashboard.view'),
    ('DISTRIBUTOR', 'dashboard.view')
ON CONFLICT DO NOTHING;
