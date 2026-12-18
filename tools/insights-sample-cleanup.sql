-- Removes the rows tools/insights-sample.sql added. LOCAL / DEV DATABASE ONLY.
-- Audit rows written while you clicked around (opening sample users, exports) stay: the audit log cannot be deleted from.
\set ON_ERROR_STOP on
BEGIN;

CREATE TEMP TABLE smp_users ON COMMIT DROP AS SELECT id FROM users WHERE email LIKE '%@sample.insights.local' AND notes = 'SAMPLE';
CREATE TEMP TABLE smp_inst ON COMMIT DROP AS SELECT id FROM institutions WHERE short_code IN ('SMP1', 'SMP2', 'SMP3');

DO $$ BEGIN
    IF to_regclass('demo_booking') IS NOT NULL THEN DELETE FROM demo_booking WHERE ref_no LIKE 'DEMO-SMP%' AND email LIKE '%@sample.insights.local'; END IF;
END $$;
DELETE FROM ticket_messages WHERE parent_type = 'ISSUE' AND ticket_id IN (SELECT id FROM support_tickets WHERE is_sample AND ref_no LIKE 'SMP-ISS-%');
DELETE FROM ticket_messages WHERE parent_type = 'FEEDBACK' AND ticket_id IN (SELECT id FROM feedback WHERE is_sample AND ref_no LIKE 'SMP-FB-%');
DELETE FROM support_status_history WHERE parent_type = 'ISSUE' AND parent_id IN (SELECT id FROM support_tickets WHERE is_sample AND ref_no LIKE 'SMP-ISS-%');
DELETE FROM support_status_history WHERE parent_type = 'FEEDBACK' AND parent_id IN (SELECT id FROM feedback WHERE is_sample AND ref_no LIKE 'SMP-FB-%');
DELETE FROM support_tickets WHERE is_sample AND ref_no LIKE 'SMP-ISS-%';
DELETE FROM feedback WHERE is_sample AND ref_no LIKE 'SMP-FB-%';
DELETE FROM login_activity WHERE user_id IN (SELECT id FROM smp_users);
DELETE FROM notification_delivery_log WHERE category = 'SAMPLE' AND demo AND subject LIKE 'SAMPLE%';
DELETE FROM agent_commissions WHERE period = 'SAMPLE' AND agent_user_id IN (SELECT id FROM smp_users);
DELETE FROM referrals WHERE referrer_code LIKE 'SMPREF%' AND referrer_user_id IN (SELECT id FROM smp_users);
DELETE FROM inst_enquiries WHERE notes = 'SAMPLE' AND email LIKE '%@sample.insights.local';
DELETE FROM qsw_upload WHERE file_name LIKE 'SAMPLE-upload-%' AND owner_id IN (SELECT id FROM smp_users);
DELETE FROM student_facilitator_mapping WHERE student_id IN (SELECT id FROM smp_users) OR facilitator_id IN (SELECT id FROM smp_users);
DELETE FROM acl_user_permissions WHERE user_id IN (SELECT id FROM smp_users);
DELETE FROM notification_delivery_log WHERE user_id IN (SELECT id FROM smp_users);
DELETE FROM users WHERE id IN (SELECT id FROM smp_users);
DELETE FROM institutions WHERE id IN (SELECT id FROM smp_inst) AND NOT EXISTS (SELECT 1 FROM users WHERE institution_id IN (SELECT id FROM smp_inst));

COMMIT;
SELECT COUNT(*) AS sample_users_left FROM users WHERE email LIKE '%@sample.insights.local';
