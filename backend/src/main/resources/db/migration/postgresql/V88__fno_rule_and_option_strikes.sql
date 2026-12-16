-- 1. F&O Volume Sell Signals: the Stoch RSI condition is now "%K and %D both above 80"; the cross of %K
--    below %D is no longer needed (owner, 2026-12-14). Days already stored used the earlier rule (1). The
--    recent ones are worked out again from their candles; nothing recorded live is changed or removed.
ALTER TABLE fno_stoch_sell_runs ADD COLUMN IF NOT EXISTS rule SMALLINT NOT NULL DEFAULT 1;

-- 2. The Option Strike Price screen. Its data is read from the connected broker at each search and is
--    never stored, so there is no table: only its permissions, its menu entry and one setting.
INSERT INTO acl_permissions (code, module, module_label, function, admin_only, sort_order) VALUES
    ('option_strikes.view',   'option_strikes', 'Option Strike Price', 'view',   TRUE, 256),
    ('option_strikes.export', 'option_strikes', 'Option Strike Price', 'export', TRUE, 257)
ON CONFLICT (code) DO NOTHING;
INSERT INTO acl_role_permissions (role_code, permission_code) VALUES
    ('ADMIN', 'option_strikes.view'), ('ADMIN', 'option_strikes.export')
ON CONFLICT DO NOTHING;
INSERT INTO acl_menu_items (menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order) VALUES
    ('option_strikes', NULL, 'Future & Option', 'Option Strike Price', '/option-strikes', 'M4 20V9M9 20V4M14 20v-8M19 20V7M2 20h20', 'option_strikes.view', TRUE, 105)
ON CONFLICT (menu_key) DO NOTHING;

INSERT INTO application_settings
    (category, setting_key, setting_name, setting_value, data_type, default_value, description,
     is_editable, is_active, display_order, config_version, created_at)
SELECT 'OPTION_STRIKES', 'fno.option.interest_rate_pct', 'Interest rate for option IV and Greeks (% a year)', '5.25', 'DOUBLE', '5.25',
       'Used only to calculate IV and Greeks on the Option Strike Price screen. Set it near the current 91-day Treasury bill yield.',
       1, 1, 10, 1, to_char(now(), 'YYYY-MM-DD"T"HH24:MI:SS')
WHERE NOT EXISTS (SELECT 1 FROM application_settings WHERE setting_key = 'fno.option.interest_rate_pct');
