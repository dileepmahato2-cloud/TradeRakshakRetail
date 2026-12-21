-- Portfolio Allocation and Stock-wise Return (phase 3C).
--
-- The brief asks for both to be visible to every role, so they get a permission of their own that
-- every role is granted, rather than borrowing trading.view: a login that may not paper-trade may
-- still look at what it holds, and sharing a permission would have tied the two together.
--
-- Additive only: one permission, its grants, and two menu rows. Nothing existing is changed.

INSERT INTO acl_permissions (code, module, module_label, function, admin_only, sort_order) VALUES
    ('portfolio.view', 'portfolio', 'Portfolio', 'view', FALSE, 575)
ON CONFLICT (code) DO NOTHING;

-- Every role, locked ones included: the screens read the signed-in reader's OWN holdings, so a
-- login with none simply sees the empty state.
INSERT INTO acl_role_permissions (role_code, permission_code)
SELECT r.code, 'portfolio.view' FROM acl_roles r
ON CONFLICT (role_code, permission_code) DO NOTHING;

INSERT INTO acl_menu_items (menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order) VALUES
    ('portfolio_allocation', NULL, 'My Trading', 'Portfolio Allocation', '/portfolio/allocation',
     'M12 3a9 9 0 109 9h-9z M12 3v9h9a9 9 0 00-9-9z',                        'portfolio.view', TRUE, 575),
    ('portfolio_returns',    NULL, 'My Trading', 'Stock-wise Return',    '/portfolio/returns',
     'M3 17l6-6 4 4 8-8M21 7v5h-5',                                          'portfolio.view', TRUE, 576)
ON CONFLICT (menu_key) DO NOTHING;
