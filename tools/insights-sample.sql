-- Application Insights sample data. LOCAL / DEV DATABASE ONLY. Never run on production.
-- Every row is marked so tools/insights-sample-cleanup.sql removes exactly these rows:
--   users:        email ends with @sample.insights.local, notes = 'SAMPLE'
--   institutions: short_code starts with 'SMP'
--   tickets/feedback: is_sample = TRUE, ref_no starts with 'SMP-'
--   other tables: rows that belong to the sample users / institutes, or subject/notes 'SAMPLE'
-- No audit_log rows are written: the audit log cannot be deleted from, so its numbers stay real.
-- Run:  psql -U postgres -d traderakshak -v ON_ERROR_STOP=1 -f tools/insights-sample.sql

\set ON_ERROR_STOP on
BEGIN;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM users WHERE email LIKE '%@sample.insights.local') THEN
        RAISE EXCEPTION 'Sample data is already loaded. Run tools/insights-sample-cleanup.sql first.';
    END IF;
END $$;

-- Three sample institutes: one with a plan ending soon and few seats, one suspended, one with no admin.
INSERT INTO institutions (name, short_code, status, max_students, plan_expiry, subscription_expiry, created_at, updated_at, city)
VALUES
 ('Sample Learning Hub (SAMPLE)',   'SMP1', 'active',    12, to_char(now() + interval '20 days', 'YYYY-MM-DD'), NULL, to_char(now() - interval '200 days', 'YYYY-MM-DD HH24:MI:SS'), to_char(now(), 'YYYY-MM-DD HH24:MI:SS'), 'Pune'),
 ('Sample Market School (SAMPLE)',  'SMP2', 'suspended', 50, to_char(now() - interval '5 days', 'YYYY-MM-DD'),  NULL, to_char(now() - interval '300 days', 'YYYY-MM-DD HH24:MI:SS'), to_char(now() - interval '6 days', 'YYYY-MM-DD HH24:MI:SS'), 'Nagpur'),
 ('Sample Finance Academy (SAMPLE)','SMP3', 'active',   100, to_char(now() + interval '300 days', 'YYYY-MM-DD'), NULL, to_char(now() - interval '90 days', 'YYYY-MM-DD HH24:MI:SS'), to_char(now(), 'YYYY-MM-DD HH24:MI:SS'), 'Indore');

-- 216 sample users. role_code is generated from user_type and the institute. Passwords are not a hash, so none of them can sign in.
WITH inst AS (
    SELECT (SELECT id FROM institutions WHERE short_code = 'SMP1') AS i1,
           (SELECT id FROM institutions WHERE short_code = 'SMP2') AS i2,
           (SELECT id FROM institutions WHERE short_code = 'SMP3') AS i3,
           (SELECT id FROM institutions WHERE name = 'Sahi Traders Academy') AS sta,
           (SELECT MIN(id) FROM institutions) AS platform
), g AS (
    SELECT n,
           CASE WHEN n <= 90 THEN 'RETAIL' WHEN n <= 110 THEN 'DISTRIBUTOR' WHEN n <= 116 THEN 'INSTITUTE'
                WHEN n <= 130 THEN 'FACILITATOR' WHEN n <= 200 THEN 'STUDENT' WHEN n <= 215 THEN 'STAFF' ELSE 'SUPER_ADMIN' END AS rc
    FROM generate_series(1, 216) n
)
INSERT INTO users (tr_user_id, name, email, mobile, password, role, user_type, institution_id, status, created_at, updated_at,
                   last_login, login_count, failed_login_count, lockout_until, plan_expiry, deleted_at, notes, otp_enabled, status_reason, status_changed_at)
SELECT 'SMP-' || lpad(n::text, 4, '0'),
       (ARRAY['Asha','Ravi','Meena','Kiran','Sanjay','Pooja','Arjun','Neha','Vikram','Divya','Rahul','Sneha'])[1 + n % 12] || ' ' ||
       (ARRAY['Sharma','Patel','Iyer','Khan','Reddy','Gupta','Nair','Das','Joshi','Singh'])[1 + n % 10] || ' ' || n,
       's' || lpad(n::text, 3, '0') || '@sample.insights.local',
       '9' || lpad((812340000 + n * 37)::text, 9, '0'),
       '!sample-no-sign-in',
       lower(rc), CASE rc WHEN 'RETAIL' THEN 'paid_subscriber' WHEN 'DISTRIBUTOR' THEN 'distributor' WHEN 'INSTITUTE' THEN 'institution_admin'
                          WHEN 'FACILITATOR' THEN 'trainer' WHEN 'STUDENT' THEN 'paid_subscriber' WHEN 'STAFF' THEN 'support_executive' ELSE 'super_admin' END,
       CASE WHEN rc IN ('INSTITUTE','FACILITATOR','STUDENT') THEN
                CASE WHEN rc = 'INSTITUTE' THEN (CASE n % 3 WHEN 0 THEN inst.i1 WHEN 1 THEN inst.i2 ELSE inst.i1 END)   -- SMP3 has no admin
                     ELSE (CASE n % 4 WHEN 0 THEN inst.i1 WHEN 1 THEN inst.i2 WHEN 2 THEN inst.i3 ELSE inst.sta END) END
            ELSE inst.platform END,
       CASE WHEN rc = 'SUPER_ADMIN' THEN 'inactive'
            WHEN n % 23 = 0 THEN 'suspended' WHEN n % 17 = 0 THEN 'pending' WHEN n % 13 = 0 THEN 'inactive' ELSE 'active' END,
       to_char(now() - make_interval(days => (n * 7) % 150, hours => n % 9), 'YYYY-MM-DD HH24:MI:SS'),
       to_char(now() - make_interval(days => (n * 3) % 40), 'YYYY-MM-DD HH24:MI:SS'),
       CASE WHEN n % 9 = 0 THEN NULL
            WHEN n % 11 = 0 THEN to_char(now() - interval '75 days', 'YYYY-MM-DD HH24:MI:SS')
            ELSE to_char(now() - make_interval(days => n % 25, hours => n % 11), 'YYYY-MM-DD HH24:MI:SS') END,
       CASE WHEN n % 9 = 0 THEN 0 ELSE 1 + n % 40 END,
       CASE WHEN n % 19 = 0 THEN 4 ELSE 0 END,
       CASE WHEN n % 19 = 0 THEN to_char(now() + interval '2 hours', 'YYYY-MM-DD HH24:MI:SS') END,
       CASE WHEN rc IN ('RETAIL','DISTRIBUTOR') THEN to_char(now() + make_interval(days => (n % 50) - 12), 'YYYY-MM-DD') END,
       CASE WHEN n % 29 = 0 THEN (now() - interval '3 days')::timestamp END,
       'SAMPLE',
       CASE WHEN n % 5 = 0 THEN 1 ELSE 0 END,
       CASE WHEN n % 23 = 0 THEN 'Sample: suspended for review' END,
       CASE WHEN n % 23 = 0 THEN (now() - make_interval(days => (n % 20)::int))::timestamp END
FROM g CROSS JOIN inst;

-- Fix the pending ones to be older than 3 days (the approvals risk), and give the deleted ones their status.
UPDATE users SET created_at = to_char(now() - interval '5 days', 'YYYY-MM-DD HH24:MI:SS')
 WHERE email LIKE '%@sample.insights.local' AND status = 'pending';
UPDATE users SET status_before_delete = status, status = 'inactive'
 WHERE email LIKE '%@sample.insights.local' AND deleted_at IS NOT NULL;

-- Students mapped to facilitators of the same institute; Sahi Traders Academy students go to trainer@sta.demo.
INSERT INTO student_facilitator_mapping (student_id, facilitator_id, institution_id, changed_at)
SELECT s.id,
       COALESCE((SELECT id FROM users WHERE email = 'trainer@sta.demo' AND institution_id = s.institution_id),
                (SELECT MIN(f.id) FROM users f WHERE f.role_code = 'FACILITATOR' AND f.institution_id = s.institution_id AND f.email LIKE '%@sample.insights.local')),
       s.institution_id, now()
FROM users s
WHERE s.email LIKE '%@sample.insights.local' AND s.role_code = 'STUDENT' AND s.deleted_at IS NULL
  AND COALESCE((SELECT id FROM users WHERE email = 'trainer@sta.demo' AND institution_id = s.institution_id),
               (SELECT MIN(f.id) FROM users f WHERE f.role_code = 'FACILITATOR' AND f.institution_id = s.institution_id AND f.email LIKE '%@sample.insights.local')) IS NOT NULL;

-- 36 reported issues with replies.
WITH su AS (
    SELECT id, institution_id, row_number() OVER (ORDER BY id) AS r FROM users
    WHERE email LIKE '%@sample.insights.local' AND role_code IN ('RETAIL','STUDENT','FACILITATOR','DISTRIBUTOR') AND deleted_at IS NULL
), t AS (
    SELECT n, (SELECT id FROM su WHERE r = 1 + (n * 5) % (SELECT COUNT(*) FROM su)) AS uid,
           (ARRAY['NEW','ASSIGNED','IN_PROGRESS','WAITING_ON_USER','RESOLVED','CLOSED','REOPENED'])[1 + n % 7] AS st,
           (ARRAY['Chart','Qualified Stocks','Sign-in','Journal','Telegram alerts','Reports'])[1 + n % 6] AS cat,
           now() - make_interval(days => (n * 2) % 21, hours => n % 10) AS made
    FROM generate_series(1, 36) n
)
INSERT INTO support_tickets (ticket_id, ref_no, user_id, institution_id, assigned_to, category, subject, title, description, priority, status,
                             created_at, updated_at, first_response_at, resolved_at, response_due, resolution_due, is_sample, version, impact)
SELECT 'SMP-ISS-' || lpad(n::text, 3, '0'), 'SMP-ISS-' || lpad(n::text, 3, '0'), t.uid, (SELECT institution_id FROM users WHERE id = t.uid),
       CASE WHEN t.st <> 'NEW' THEN (SELECT id FROM users WHERE email = 'support@demo.local') END,
       t.cat, 'Sample issue ' || n, 'Sample issue ' || n || ': ' || t.cat || ' screen', 'SAMPLE. Something on the ' || t.cat || ' screen did not look right.',
       (ARRAY['P1','P2','P3','P4'])[1 + n % 4], t.st,
       to_char(t.made, 'YYYY-MM-DD HH24:MI:SS'), to_char(LEAST(t.made + interval '5 hours', now()), 'YYYY-MM-DD HH24:MI:SS'),
       CASE WHEN t.st <> 'NEW' THEN to_char(LEAST(t.made + make_interval(hours => 1 + n % 7), now() - interval '1 minute'), 'YYYY-MM-DD HH24:MI:SS') END,
       CASE WHEN t.st IN ('RESOLVED','CLOSED') THEN to_char(LEAST(t.made + make_interval(hours => 10 + n % 30), now()), 'YYYY-MM-DD HH24:MI:SS') END,
       t.made + interval '4 hours', t.made + interval '3 days', TRUE, 1, 'Some users'
FROM t;

INSERT INTO ticket_messages (ticket_id, sender_id, message, is_internal, created_at, parent_type)
SELECT t.id, t.user_id, 'SAMPLE. Here are more details about what happened.', 0, to_char(insight_ts(t.created_at) + interval '30 minutes', 'YYYY-MM-DD HH24:MI:SS'), 'ISSUE'
FROM support_tickets t WHERE t.is_sample AND t.ref_no LIKE 'SMP-ISS-%'
UNION ALL
SELECT t.id, t.assigned_to, 'SAMPLE. Thank you, we are looking into it.', 0, t.first_response_at, 'ISSUE'
FROM support_tickets t WHERE t.is_sample AND t.ref_no LIKE 'SMP-ISS-%' AND t.first_response_at IS NOT NULL
UNION ALL
SELECT t.id, t.assigned_to, 'SAMPLE staff note: checked the logs, nothing unusual.', 1, t.first_response_at, 'ISSUE'
FROM support_tickets t WHERE t.is_sample AND t.ref_no LIKE 'SMP-ISS-%' AND t.first_response_at IS NOT NULL AND t.id % 2 = 0;

-- 24 feedback items, most rated.
WITH su AS (
    SELECT id, institution_id, row_number() OVER (ORDER BY id DESC) AS r FROM users
    WHERE email LIKE '%@sample.insights.local' AND role_code IN ('RETAIL','STUDENT','FACILITATOR') AND deleted_at IS NULL
)
INSERT INTO feedback (ref_no, user_id, institution_id, section, message, title, category, status, rating, created_at, updated_at, is_sample, version)
SELECT 'SMP-FB-' || lpad(n::text, 3, '0'), su.id, su.institution_id, 'Sample',
       'SAMPLE feedback number ' || n, 'Sample feedback ' || n,
       (ARRAY['Idea','Praise','Complaint','Other'])[1 + n % 4],
       (ARRAY['SUBMITTED','UNDER_REVIEW','PLANNED','RELEASED','DECLINED','CLOSED'])[1 + n % 6],
       CASE WHEN n % 5 = 0 THEN NULL ELSE 1 + n % 5 END,
       to_char(now() - make_interval(days => n % 25), 'YYYY-MM-DD HH24:MI:SS'), to_char(now() - make_interval(days => (n % 20)::int), 'YYYY-MM-DD HH24:MI:SS'), TRUE, 1
FROM generate_series(1, 24) n JOIN su ON su.r = n;

INSERT INTO ticket_messages (ticket_id, sender_id, message, is_internal, created_at, parent_type)
SELECT f.id, (SELECT id FROM users WHERE email = 'support@demo.local'), 'SAMPLE. Thank you for the feedback.', 0, f.updated_at, 'FEEDBACK'
FROM feedback f WHERE f.is_sample AND f.ref_no LIKE 'SMP-FB-%' AND f.status <> 'SUBMITTED';

-- Sign-ins over the last 30 days: laptop and mobile, a few refused (wrong password, wrong two-step code).
INSERT INTO login_activity (user_id, login_name, login_type, success, reason, ip, device, login_at)
SELECT u.id, u.email, 'password', (k % 9 <> 0),
       CASE WHEN k % 9 = 0 THEN (CASE WHEN k % 2 = 0 THEN 'Wrong password' ELSE 'Wrong two-step code' END) END,
       '10.0.' || (k % 200) || '.' || (u.id % 250),
       CASE WHEN k % 3 = 0 THEN 'Mozilla/5.0 (Linux; Android 14) Mobile SAMPLE' ELSE 'Mozilla/5.0 (Windows NT 10.0) SAMPLE' END,
       date_trunc('day', now()) - make_interval(days => k % 30) + make_interval(hours => 7 + (k * 5) % 15, mins => k % 60)
FROM users u CROSS JOIN generate_series(1, 4) k0
CROSS JOIN LATERAL (SELECT (u.id * 7 + k0 * 13)::int AS k) kk
WHERE u.email LIKE '%@sample.insights.local' AND u.deleted_at IS NULL AND u.login_count > 0;

-- Telegram posts: sent and failed, platform channel and institutes.
INSERT INTO notification_delivery_log (user_id, channel, notification_type, subject, message, recipient, status, error_message, created_at, sent_at, attempts, institute_id, demo, category)
SELECT (SELECT MIN(id) FROM users WHERE role_code = 'SUPER_ADMIN'), 'TELEGRAM', 'QS_ALERT', 'SAMPLE Telegram post ' || n, 'SAMPLE', 'sample-channel',
       CASE WHEN n % 6 = 0 THEN 'FAILED' ELSE 'SENT' END, CASE WHEN n % 6 = 0 THEN 'Sample: chat not found' END,
       to_char(now() - make_interval(days => n % 20, hours => n % 8), 'YYYY-MM-DD HH24:MI:SS'),
       CASE WHEN n % 6 <> 0 THEN to_char(now() - make_interval(days => n % 20, hours => n % 8), 'YYYY-MM-DD HH24:MI:SS') END,
       CASE WHEN n % 4 = 0 THEN 3 ELSE 1 END,
       CASE n % 3 WHEN 0 THEN NULL WHEN 1 THEN (SELECT id FROM institutions WHERE name = 'Sahi Traders Academy') ELSE (SELECT id FROM institutions WHERE short_code = 'SMP1') END,
       TRUE, 'SAMPLE'
FROM generate_series(1, 42) n;

-- Distributors: referrals and sales (some commissions pending for more than 30 days).
WITH d AS (SELECT id, row_number() OVER (ORDER BY id) AS r FROM users WHERE email LIKE '%@sample.insights.local' AND role_code = 'DISTRIBUTOR'),
     rt AS (SELECT id, row_number() OVER (ORDER BY id) AS r FROM users WHERE email LIKE '%@sample.insights.local' AND role_code = 'RETAIL')
INSERT INTO referrals (referrer_code, referrer_user_id, referred_user_id, referred_at, status)
SELECT 'SMPREF' || d.id, d.id, rt.id, to_char(now() - make_interval(days => (rt.r % 60)::int), 'YYYY-MM-DD HH24:MI:SS'), CASE WHEN rt.r % 3 = 0 THEN 'converted' ELSE 'joined' END
FROM rt JOIN d ON d.r = 1 + rt.r % 8 WHERE rt.r <= 30;

INSERT INTO agent_commissions (agent_user_id, agent_id, user_id, subscriber_user_id, plan_name, plan_amount, payment_amount, commission_pct, commission_amount, total_commission, status, created_at, period)
SELECT r.referrer_user_id, r.referrer_user_id, r.referred_user_id, r.referred_user_id, 'Sample plan', 999, 999, 10, 99.9, 99.9,
       CASE WHEN r.id % 3 = 0 THEN 'paid' ELSE 'pending' END,
       to_char(now() - make_interval(days => (5 + r.id % 50)::int), 'YYYY-MM-DD HH24:MI:SS'), 'SAMPLE'
FROM referrals r WHERE r.referrer_code LIKE 'SMPREF%' AND r.status = 'converted' OR (r.referrer_code LIKE 'SMPREF%' AND r.id % 2 = 0);

-- Enquiries: new, older than 48 hours, converted.
INSERT INTO inst_enquiries (institution_id, enquirer_name, email, phone, source, status, notes, created_at, converted_at)
SELECT COALESCE((SELECT id FROM institutions WHERE short_code = 'SMP1'), 1),
       'Sample enquirer ' || n, 'enq' || n || '@sample.insights.local', '98' || lpad((76540000 + n)::text, 8, '0'), 'Website',
       CASE WHEN n % 4 = 0 THEN 'converted' WHEN n % 3 = 0 THEN 'contacted' ELSE 'new' END, 'SAMPLE',
       to_char(now() - make_interval(days => n % 14, hours => n % 6), 'YYYY-MM-DD HH24:MI:SS'),
       CASE WHEN n % 4 = 0 THEN to_char(now() - make_interval(days => n % 7), 'YYYY-MM-DD HH24:MI:SS') END
FROM generate_series(1, 20) n;

-- An Employee with extra permissions beyond the role (access-control risk).
INSERT INTO acl_user_permissions (user_id, permission_code, allowed, updated_at)
SELECT u.id, p.code, TRUE, now() - interval '2 days'
FROM (SELECT MIN(id) AS id FROM users WHERE email LIKE '%@sample.insights.local' AND role_code = 'STAFF' AND deleted_at IS NULL) u
CROSS JOIN (SELECT code FROM acl_permissions WHERE NOT admin_only AND code NOT IN (SELECT permission_code FROM acl_role_permissions WHERE role_code = 'STAFF')
            AND module NOT IN ('real_trading','broker','auto_trade') ORDER BY code LIMIT 6) p
ON CONFLICT DO NOTHING;

-- Uploads with skipped rows.
INSERT INTO qsw_upload (owner_id, institute_id, file_name, file_size, columns, rows_read, rows_saved, rows_skipped, uploaded_by, uploaded_at)
SELECT u.id, NULL, 'SAMPLE-upload-' || u.id || '.csv', 2048, '[]'::jsonb, 40, 40 - (u.id % 6), u.id % 6, u.id, now() - make_interval(days => (u.id % 25)::int)
FROM users u WHERE u.email LIKE '%@sample.insights.local' AND u.role_code = 'RETAIL' AND u.id % 10 = 0;

-- Demo bookings (only when the registration migration V124 is applied).
DO $$
BEGIN
    IF to_regclass('demo_booking') IS NOT NULL THEN
        INSERT INTO demo_booking (ref_no, full_name, email, mobile, mode, slot_at, status, verified_by, assigned_to, outcome_note, created_at, updated_at)
        SELECT 'DEMO-SMP' || lpad(n::text, 3, '0'), 'Sample visitor ' || n,
               CASE WHEN n % 5 = 0 THEN 's' || lpad((n * 3)::text, 3, '0') || '@sample.insights.local' ELSE 'demo' || n || '@sample.insights.local' END,
               '97' || lpad((12340000 + n)::text, 8, '0'),
               CASE WHEN n % 3 = 0 THEN 'IN_PERSON' ELSE 'ONLINE' END,
               date_trunc('hour', now() AT TIME ZONE 'Asia/Kolkata') + make_interval(days => n - 12, hours => 0) + make_interval(mins => n),
               CASE WHEN n > 12 THEN (CASE WHEN n % 4 = 0 THEN 'CONFIRMED' ELSE 'REQUESTED' END)
                    ELSE (ARRAY['COMPLETED','NO_SHOW','CANCELLED','COMPLETED'])[1 + n % 4] END,
               CASE WHEN n % 2 = 0 THEN 'EMAIL' ELSE 'SMS' END,
               CASE WHEN n % 3 = 0 THEN (SELECT id FROM users WHERE email = 'salesmanager@demo.local') WHEN n % 3 = 1 THEN (SELECT id FROM users WHERE email = 'support@demo.local') END,
               CASE WHEN n <= 12 AND n % 4 IN (0, 1) THEN 'SAMPLE outcome note' END,
               now() - make_interval(days => 20 - n % 20), now()
        FROM generate_series(1, 18) n;
    END IF;
END $$;

COMMIT;

SELECT 'users' AS what, COUNT(*) FROM users WHERE email LIKE '%@sample.insights.local'
UNION ALL SELECT 'issues', COUNT(*) FROM support_tickets WHERE is_sample AND ref_no LIKE 'SMP-ISS-%'
UNION ALL SELECT 'feedback', COUNT(*) FROM feedback WHERE is_sample AND ref_no LIKE 'SMP-FB-%'
UNION ALL SELECT 'replies', COUNT(*) FROM ticket_messages m WHERE m.message LIKE 'SAMPLE%'
UNION ALL SELECT 'sign-ins', COUNT(*) FROM login_activity WHERE device LIKE '%SAMPLE'
UNION ALL SELECT 'telegram', COUNT(*) FROM notification_delivery_log WHERE category = 'SAMPLE';
