-- Application Insights (2026-12-18): who uses the application, the risks in running it, and the
-- reported issues and feedback, with a click-through to the records behind every number.
-- Reads existing tables only; the one new table holds the risk rules the Super Admin edits.

-- 1. Text date columns hold both "2026-08-23 17:11:13+05:30" and "2026-12-17 00:31:55" (IST, no zone).
--    One reader for all of them, in IST, that never fails a query on a malformed value.
CREATE OR REPLACE FUNCTION insight_ts(t TEXT) RETURNS TIMESTAMP
LANGUAGE plpgsql STABLE AS $$
BEGIN
    IF t IS NULL OR btrim(t) = '' THEN RETURN NULL; END IF;
    IF t ~ '([+-]\d{2}(:?\d{2})?|Z)$' THEN
        RETURN (t::timestamptz AT TIME ZONE 'Asia/Kolkata');
    END IF;
    RETURN t::timestamp;
EXCEPTION WHEN others THEN
    RETURN NULL;
END $$;

-- 2. Permissions. Sections are separate, so an Employee can be given only what their job needs
--    (Support: issues and feedback; Finance: distributor sales and commission).
INSERT INTO acl_permissions (code, module, module_label, function, admin_only, sort_order) VALUES
    ('insights.view',          'insights',          'Application Insights: view',                 'view',   FALSE, 149),
    ('insights.export',        'insights',          'Application Insights: export',               'export', FALSE, 149),
    ('insights_user.view',     'insights_user',     'Application Insights: open user details',    'view',   FALSE, 149),
    ('insights_reply.edit',    'insights_reply',    'Application Insights: reply to issues',      'edit',   FALSE, 149),
    ('insights_users.view',    'insights_users',    'Application Insights section: users',        'view',   FALSE, 149),
    ('insights_risks.view',    'insights_risks',    'Application Insights section: risks',        'view',   FALSE, 149),
    ('insights_support.view',  'insights_support',  'Application Insights section: issues and feedback', 'view', FALSE, 149),
    ('insights_usage.view',    'insights_usage',    'Application Insights section: usage and sign-ins', 'view', FALSE, 149),
    ('insights_sales.view',    'insights_sales',    'Application Insights section: enquiries and distributors', 'view', FALSE, 149)
ON CONFLICT (code) DO NOTHING;

-- Admins: everything. Institute Admin: their own institute. Facilitator: their mapped students.
-- Employees get nothing by default; the Super Admin gives them the sections and institutes they need.
INSERT INTO acl_role_permissions (role_code, permission_code)
SELECT 'ADMIN', code FROM acl_permissions WHERE module LIKE 'insights%'
ON CONFLICT DO NOTHING;
INSERT INTO acl_role_permissions (role_code, permission_code)
SELECT 'INSTITUTE', p FROM unnest(ARRAY['insights.view','insights.export','insights_user.view','insights_reply.edit',
       'insights_users.view','insights_risks.view','insights_support.view','insights_usage.view']) AS p
ON CONFLICT DO NOTHING;
INSERT INTO acl_role_permissions (role_code, permission_code)
SELECT 'FACILITATOR', p FROM unnest(ARRAY['insights.view','insights_user.view',
       'insights_users.view','insights_risks.view','insights_support.view','insights_usage.view']) AS p
ON CONFLICT DO NOTHING;

-- 3. Menu: Administration > Application Insights, first in the section.
INSERT INTO acl_menu_items (menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order) VALUES
    ('insights', NULL, 'Administration', 'Application Insights', '/insights', 'M4 19V9m5 10V5m5 14v-7m5 7V3', 'insights.view', TRUE, 150)
ON CONFLICT (menu_key) DO NOTHING;

-- 4. Risk rules. Level: High from high_from, Medium from medium_from, otherwise Low.
--    param_days is the rule's own period (expiring within, older than, no sign-in for ...).
CREATE TABLE IF NOT EXISTS insight_risk_rule (
    rule_key    TEXT PRIMARY KEY,
    segment     TEXT NOT NULL,
    label       TEXT NOT NULL,
    owner       TEXT NOT NULL,
    next_step   TEXT NOT NULL,
    param_days  INTEGER,
    medium_from INTEGER NOT NULL CHECK (medium_from >= 1),
    high_from   INTEGER NOT NULL CHECK (high_from >= 1),
    enabled     BOOLEAN NOT NULL DEFAULT TRUE,
    sort_order  INTEGER NOT NULL,
    updated_by  BIGINT,
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (high_from >= medium_from)
);

INSERT INTO insight_risk_rule (rule_key, segment, label, owner, next_step, param_days, medium_from, high_from, sort_order) VALUES
 ('acc_locked',          'ACCOUNTS',   'Locked accounts',                              'Support',      'Check why each account locked, then unlock it in Accounts or contact the user.', NULL, 1, 10, 10),
 ('acc_suspended',       'ACCOUNTS',   'Suspended accounts',                           'Super Admin',  'Review the reason on each account; restore or delete it.', NULL, 1, 10, 11),
 ('acc_failed_signins',  'ACCOUNTS',   'Repeated failed sign-ins (3 or more)',         'Security',     'Contact the user; if it was not them, reset the password and turn on two-step sign-in.', NULL, 3, 10, 12),
 ('acc_no_admin',        'ACCOUNTS',   'Users whose institute has no active admin',    'Super Admin',  'Appoint or reactivate an Institute Admin for these institutes.', NULL, 1, 20, 13),
 ('acc_dormant',         'ACCOUNTS',   'No sign-in for 60+ days',                      'Support',      'Send a reminder; mark the account inactive if it is no longer needed.', 60, 20, 100, 14),
 ('inst_expiring',       'INSTITUTES', 'Plan expiring in 60 days or expired',          'Sales',        'Contact the institute about renewal before the plan ends.', 60, 1, 3, 20),
 ('inst_seats',          'INSTITUTES', 'Seats over 90 percent used',                   'Sales',        'Offer more seats or ask the institute to remove unused logins.', NULL, 1, 3, 21),
 ('inst_no_admin',       'INSTITUTES', 'Institutes with no active admin',              'Super Admin',  'Appoint or reactivate an Institute Admin.', NULL, 1, 2, 22),
 ('inst_suspended',      'INSTITUTES', 'Suspended institutes',                         'Super Admin',  'Review the reason; restore or close the institute.', NULL, 1, 3, 23),
 ('rd_expiring',         'RETAIL',     'Retail and Distributor plans expiring soon',   'Sales',        'Remind the user to renew before the plan ends.', 15, 5, 25, 30),
 ('rd_overdue',          'RETAIL',     'Overdue renewals (plan ended, still active)',  'Finance',      'Collect the renewal or change the account to inactive.', NULL, 1, 10, 31),
 ('rd_commission',       'RETAIL',     'Commission pending too long',                  'Finance',      'Approve or reject the pending commission entries.', 30, 1, 10, 32),
 ('rd_approvals',        'RETAIL',     'Pending approvals not handled in 3 days',      'Support',      'Approve or reject the pending accounts.', 3, 1, 5, 33),
 ('ac_extra_perms',      'ACCESS',     'Users with extra permissions beyond their role','Super Admin', 'Check each extra permission is still needed; remove the rest on the Permissions screen.', NULL, 5, 20, 40),
 ('ac_extra_super',      'ACCESS',     'Additional Super Admins',                      'Super Admin',  'Keep one Super Admin; change the others to Admin.', NULL, 1, 2, 41),
 ('ac_staff_wide',       'ACCESS',     'Employees with wide access (10+ functions)',   'Super Admin',  'Narrow these Employees to the functions their job needs.', 10, 1, 5, 42),
 ('ac_changes',          'ACCESS',     'Access changes in the last 7 days',            'Super Admin',  'Confirm each change was intended.', 7, 5, 20, 43),
 ('al_tg_failed',        'ALERTS',     'Failed Telegram posts (last 7 days)',          'Support',      'Check the bot and channel settings in Telegram alerts, then retry.', 7, 1, 10, 50),
 ('al_tg_retries',       'ALERTS',     'Telegram posts that needed retries (last 7 days)','Support',   'Check the channel connection is stable.', 7, 3, 20, 51),
 ('al_feed_late',        'ALERTS',     'Market data not updated for 2+ working days',          'Data team',    'Check the Market Data broker connection and the nightly fetch.', 2, 1, 1, 52),
 ('al_lag_off',          'ALERTS',     '30-day price lag for institutes is off or below 30', 'Super Admin', 'Set the institute lag back to 30 days on the Data Lag screen.', 30, 1, 1, 53),
 ('al_uploads',          'ALERTS',     'Uploads with skipped rows (last 30 days)',     'Support',      'Open each upload and fix the rows that were skipped.', 30, 3, 15, 54),
 ('co_minors',           'COMPLIANCE', 'Under-18 users without parental consent',      'Compliance',   'Record date of birth and parental consent for learners under 18.', NULL, 1, 1, 60),
 ('co_words',            'COMPLIANCE', 'Forbidden words rejected (last 30 days)',      'Compliance',   'Remind the users that alerts and names never use these words.', 30, 5, 20, 61),
 ('co_enquiries',        'COMPLIANCE', 'Enquiries not answered in 48 hours',           'Sales',        'Reply to these enquiries today.', 2, 1, 5, 62),
 ('dm_unconfirmed',      'COMPLIANCE', 'Demo bookings not confirmed within 1 day',     'Sales',        'Confirm, reschedule or cancel these demos on the Demos desk.', 1, 1, 5, 64),
 ('co_old_issues',       'COMPLIANCE', 'Open reported issues older than 7 days',       'Support',      'Reply, resolve or close these issues.', 7, 1, 5, 63),
 ('se_pw_resets',        'SECURITY',   'Password resets (last 7 days)',                'Security',     'Confirm each reset was asked for by the user.', 7, 5, 20, 70),
 ('se_2fa_fail',         'SECURITY',   'Two-step sign-in failures (last 7 days)',      'Security',     'Contact the user; if it was not them, reset the password.', 7, 3, 10, 71),
 ('se_admin_others',     'SECURITY',   'Staff opening other users'' data (last 7 days)','Security',    'Check each access had a reason.', 7, 20, 100, 72)
ON CONFLICT (rule_key) DO NOTHING;
