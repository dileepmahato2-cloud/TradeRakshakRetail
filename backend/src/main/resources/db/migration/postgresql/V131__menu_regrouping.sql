-- Re-group the sidebar into the sections of the enhancement brief.
--
-- Every one of the 62 menu items keeps its route, its permission_code, its icon and its
-- menu_key. Only `section` and `sort_order` move, so no deep link changes and no role gains
-- or loses a screen: PermissionService still filters the same list by the same permissions.
--
-- One label changes, and only because it was approved in writing: `tracker` becomes
-- "Market Health Checkup". It was seeded as "Stock Tracker Dashboard" and V100 had already
-- renamed it to "Market Intelligence", which now collides with the section of that name.
-- The matching acl_permissions.module_label follows it, as V100 did for the pair.
--
-- Sections are numbered in hundreds so a later insert has room between items.
-- Reversible: db/rollback/postgresql/V131__menu_regrouping_down.sql restores every previous
-- section, sort_order and label exactly.

-- Dashboard
UPDATE acl_menu_items SET section = 'Dashboard', sort_order = 100 WHERE menu_key = 'home';

-- Market Intelligence
UPDATE acl_menu_items SET section = 'Market Intelligence', sort_order = 200, label = 'Market Health Checkup' WHERE menu_key = 'tracker';
UPDATE acl_menu_items SET section = 'Market Intelligence', sort_order = 210 WHERE menu_key = 'chart';
UPDATE acl_menu_items SET section = 'Market Intelligence', sort_order = 220 WHERE menu_key = 'fii_dii';
UPDATE acl_menu_items SET section = 'Market Intelligence', sort_order = 230 WHERE menu_key = 'events';
UPDATE acl_menu_items SET section = 'Market Intelligence', sort_order = 240 WHERE menu_key = 'data_warehouse';

-- Screening & Strategy
UPDATE acl_menu_items SET section = 'Screening & Strategy', sort_order = 300 WHERE menu_key = 'scanner';
UPDATE acl_menu_items SET section = 'Screening & Strategy', sort_order = 310 WHERE menu_key = 'my_logic';
UPDATE acl_menu_items SET section = 'Screening & Strategy', sort_order = 320 WHERE menu_key = 'qualified_stocks';
UPDATE acl_menu_items SET section = 'Screening & Strategy', sort_order = 330 WHERE menu_key = 'stock_upload';

-- Derivatives (F&O)
UPDATE acl_menu_items SET section = 'Derivatives (F&O)', sort_order = 400 WHERE menu_key = 'fno_signals';
UPDATE acl_menu_items SET section = 'Derivatives (F&O)', sort_order = 410 WHERE menu_key = 'option_strikes';

-- My Trading
UPDATE acl_menu_items SET section = 'My Trading', sort_order = 500 WHERE menu_key = 'trading';
UPDATE acl_menu_items SET section = 'My Trading', sort_order = 510 WHERE menu_key = 'auto_trade';
UPDATE acl_menu_items SET section = 'My Trading', sort_order = 520 WHERE menu_key = 'journal';
UPDATE acl_menu_items SET section = 'My Trading', sort_order = 530 WHERE menu_key = 'journal_record';
UPDATE acl_menu_items SET section = 'My Trading', sort_order = 540 WHERE menu_key = 'journal_open';
UPDATE acl_menu_items SET section = 'My Trading', sort_order = 550 WHERE menu_key = 'journal_all';
UPDATE acl_menu_items SET section = 'My Trading', sort_order = 560 WHERE menu_key = 'journal_sync';
UPDATE acl_menu_items SET section = 'My Trading', sort_order = 570 WHERE menu_key = 'pnl';
UPDATE acl_menu_items SET section = 'My Trading', sort_order = 580 WHERE menu_key = 'broker';
UPDATE acl_menu_items SET section = 'My Trading', sort_order = 590 WHERE menu_key = 'broker_connections';

-- Reports
UPDATE acl_menu_items SET section = 'Reports', sort_order = 600 WHERE menu_key = 'reports';

-- Learning
UPDATE acl_menu_items SET section = 'Learning', sort_order = 700 WHERE menu_key = 'learning_my';
UPDATE acl_menu_items SET section = 'Learning', sort_order = 710 WHERE menu_key = 'learning_manage';
UPDATE acl_menu_items SET section = 'Learning', sort_order = 720 WHERE menu_key = 'fee_records';
UPDATE acl_menu_items SET section = 'Learning', sort_order = 730 WHERE menu_key = 'students';
UPDATE acl_menu_items SET section = 'Learning', sort_order = 740 WHERE menu_key = 'facilitators';
UPDATE acl_menu_items SET section = 'Learning', sort_order = 750 WHERE menu_key = 'my_students';
UPDATE acl_menu_items SET section = 'Learning', sort_order = 760 WHERE menu_key = 'mapping';

-- Business
UPDATE acl_menu_items SET section = 'Business', sort_order = 800 WHERE menu_key = 'distributor_home';

-- Administration
UPDATE acl_menu_items SET section = 'Administration', sort_order = 900 WHERE menu_key = 'users';
UPDATE acl_menu_items SET section = 'Administration', sort_order = 910 WHERE menu_key = 'user_hierarchy';
UPDATE acl_menu_items SET section = 'Administration', sort_order = 920 WHERE menu_key = 'institutes';
UPDATE acl_menu_items SET section = 'Administration', sort_order = 930 WHERE menu_key = 'permissions';
UPDATE acl_menu_items SET section = 'Administration', sort_order = 940 WHERE menu_key = 'accounts';
UPDATE acl_menu_items SET section = 'Administration', sort_order = 950 WHERE menu_key = 'employee_templates';
UPDATE acl_menu_items SET section = 'Administration', sort_order = 960 WHERE menu_key = 'institute_ceiling';
UPDATE acl_menu_items SET section = 'Administration', sort_order = 970 WHERE menu_key = 'registrations';
UPDATE acl_menu_items SET section = 'Administration', sort_order = 980 WHERE menu_key = 'demo_desk';
UPDATE acl_menu_items SET section = 'Administration', sort_order = 990 WHERE menu_key = 'issue_desk';
UPDATE acl_menu_items SET section = 'Administration', sort_order = 1000 WHERE menu_key = 'feedback_desk';
UPDATE acl_menu_items SET section = 'Administration', sort_order = 1010 WHERE menu_key = 'insights';
UPDATE acl_menu_items SET section = 'Administration', sort_order = 1020 WHERE menu_key = 'data_hub';
UPDATE acl_menu_items SET section = 'Administration', sort_order = 1030 WHERE menu_key = 'data_lag';
UPDATE acl_menu_items SET section = 'Administration', sort_order = 1040 WHERE menu_key = 'unusual_alerts';
UPDATE acl_menu_items SET section = 'Administration', sort_order = 1050 WHERE menu_key = 'telegram_alerts';
UPDATE acl_menu_items SET section = 'Administration', sort_order = 1060 WHERE menu_key = 'kill_switch';
UPDATE acl_menu_items SET section = 'Administration', sort_order = 1070 WHERE menu_key = 'scanner_settings';
UPDATE acl_menu_items SET section = 'Administration', sort_order = 1080 WHERE menu_key = 'system_settings';
UPDATE acl_menu_items SET section = 'Administration', sort_order = 1090 WHERE menu_key = 'white_label_admin';
UPDATE acl_menu_items SET section = 'Administration', sort_order = 1100 WHERE menu_key = 'white_label_inst';
UPDATE acl_menu_items SET section = 'Administration', sort_order = 1110 WHERE menu_key = 'distribution_admin';
UPDATE acl_menu_items SET section = 'Administration', sort_order = 1120 WHERE menu_key = 'login_activity';
UPDATE acl_menu_items SET section = 'Administration', sort_order = 1130 WHERE menu_key = 'audit_log';

-- Settings
UPDATE acl_menu_items SET section = 'Settings', sort_order = 1000 WHERE menu_key = 'indicator';
UPDATE acl_menu_items SET section = 'Settings', sort_order = 1010 WHERE menu_key = 'notifications';
UPDATE acl_menu_items SET section = 'Settings', sort_order = 1020 WHERE menu_key = 'my_requests';
UPDATE acl_menu_items SET section = 'Settings', sort_order = 1030 WHERE menu_key = 'profile';
UPDATE acl_menu_items SET section = 'Settings', sort_order = 1040 WHERE menu_key = 'two_factor';
UPDATE acl_menu_items SET section = 'Settings', sort_order = 1050 WHERE menu_key = 'issues';
UPDATE acl_menu_items SET section = 'Settings', sort_order = 1060 WHERE menu_key = 'feedback';

UPDATE acl_permissions
   SET module_label = 'Market Health Checkup'
 WHERE module = 'tracker' AND module_label = 'Market Intelligence';
