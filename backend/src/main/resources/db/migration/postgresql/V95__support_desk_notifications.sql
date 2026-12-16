-- Phase 6: notification centre, System Issue and Feedback queues (TradeRakshak_Feedback_SystemIssue_Design v1.0).
--
-- No second copy of anything: system issues stay in support_tickets and feedback stays in feedback; both gain
-- the workflow columns. Replies go in the existing ticket_messages (now for both kinds), in-app notifications in
-- the existing notification_delivery_log (channel IN_APP). Only the status timeline and the SLA policy are new.

-- ── System issues: workflow, numbering and SLA columns ───────────────────────────────────────────────────
ALTER TABLE support_tickets
    ADD COLUMN IF NOT EXISTS ref_no                   TEXT,
    ADD COLUMN IF NOT EXISTS title                    TEXT,
    ADD COLUMN IF NOT EXISTS impact                   TEXT,
    ADD COLUMN IF NOT EXISTS steps                    TEXT,
    ADD COLUMN IF NOT EXISTS observed_at              TEXT,
    ADD COLUMN IF NOT EXISTS page_url                 TEXT,
    ADD COLUMN IF NOT EXISTS client_info              TEXT,
    ADD COLUMN IF NOT EXISTS is_sample                BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS response_due             TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS resolution_due           TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS sla_paused_at            TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS sla_left_response_min    INTEGER,
    ADD COLUMN IF NOT EXISTS sla_left_resolution_min  INTEGER,
    ADD COLUMN IF NOT EXISTS due_soon_sent_at         TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS escalated_at             TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS reopen_count             INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS merged_into              BIGINT,
    ADD COLUMN IF NOT EXISTS version                  INTEGER NOT NULL DEFAULT 0;

-- Earlier rows: the old words become the workflow's, and each gets a number in the new form.
UPDATE support_tickets SET status = 'NEW' WHERE status IS NULL OR status IN ('Open', 'open', 'OPEN');
UPDATE support_tickets SET status = 'RESOLVED' WHERE status IN ('Resolved', 'resolved');
UPDATE support_tickets SET status = 'CLOSED' WHERE status IN ('Closed', 'closed');
UPDATE support_tickets SET priority = CASE priority WHEN 'High' THEN 'P2' WHEN 'Low' THEN 'P4' WHEN 'Critical' THEN 'P1' ELSE 'P3' END
 WHERE priority IS NULL OR priority NOT IN ('P1', 'P2', 'P3', 'P4');
UPDATE support_tickets SET title = COALESCE(NULLIF(subject, ''), 'Issue') WHERE title IS NULL;
UPDATE support_tickets t SET ref_no = n.ref FROM (
    SELECT id, 'SI-' || to_char(COALESCE(NULLIF(created_at, '')::timestamp, now()), 'YYMM') || '-' ||
           lpad(row_number() OVER (PARTITION BY to_char(COALESCE(NULLIF(created_at, '')::timestamp, now()), 'YYMM') ORDER BY id)::text, 4, '0') AS ref
      FROM support_tickets WHERE ref_no IS NULL) n
 WHERE t.id = n.id;
CREATE UNIQUE INDEX IF NOT EXISTS uq_support_tickets_ref_no ON support_tickets (ref_no);
CREATE INDEX IF NOT EXISTS idx_support_tickets_open ON support_tickets (status, resolution_due) WHERE status NOT IN ('CLOSED', 'RESOLVED');

-- ── Feedback: workflow and numbering columns ─────────────────────────────────────────────────────────────
ALTER TABLE feedback
    ADD COLUMN IF NOT EXISTS ref_no           TEXT,
    ADD COLUMN IF NOT EXISTS institution_id   INTEGER,
    ADD COLUMN IF NOT EXISTS category         TEXT,
    ADD COLUMN IF NOT EXISTS title            TEXT,
    ADD COLUMN IF NOT EXISTS assigned_to      INTEGER,
    ADD COLUMN IF NOT EXISTS decision_reason  TEXT,
    ADD COLUMN IF NOT EXISTS is_sample        BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS updated_at       TEXT,
    ADD COLUMN IF NOT EXISTS version          INTEGER NOT NULL DEFAULT 0;

UPDATE feedback SET status = 'SUBMITTED' WHERE status IS NULL OR status IN ('Open', 'open', 'OPEN');
UPDATE feedback SET status = 'CLOSED' WHERE status IN ('Closed', 'closed', 'Resolved', 'resolved');
UPDATE feedback SET category = COALESCE(NULLIF(section, ''), 'Other') WHERE category IS NULL;
UPDATE feedback SET title = left(COALESCE(NULLIF(message, ''), 'Feedback'), 80) WHERE title IS NULL;
UPDATE feedback f SET institution_id = u.institution_id FROM users u WHERE u.id = f.user_id AND f.institution_id IS NULL;
UPDATE feedback t SET ref_no = n.ref FROM (
    SELECT id, 'FB-' || to_char(COALESCE(NULLIF(created_at, '')::timestamp, now()), 'YYMM') || '-' ||
           lpad(row_number() OVER (PARTITION BY to_char(COALESCE(NULLIF(created_at, '')::timestamp, now()), 'YYMM') ORDER BY id)::text, 4, '0') AS ref
      FROM feedback WHERE ref_no IS NULL) n
 WHERE t.id = n.id;
CREATE UNIQUE INDEX IF NOT EXISTS uq_feedback_ref_no ON feedback (ref_no);

-- ── Replies for both kinds in the existing message table ────────────────────────────────────────────────
ALTER TABLE ticket_messages ADD COLUMN IF NOT EXISTS parent_type TEXT NOT NULL DEFAULT 'ISSUE';
CREATE INDEX IF NOT EXISTS idx_ticket_messages_parent ON ticket_messages (parent_type, ticket_id, id);

-- ── In-app notifications in the existing delivery log ────────────────────────────────────────────────────
ALTER TABLE notification_delivery_log ADD COLUMN IF NOT EXISTS link TEXT;
CREATE INDEX IF NOT EXISTS idx_notification_inapp ON notification_delivery_log (user_id, id DESC) WHERE channel = 'IN_APP';

-- ── Status timeline (new: nothing held it before) ───────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS support_status_history (
    id           BIGSERIAL PRIMARY KEY,
    parent_type  TEXT NOT NULL CHECK (parent_type IN ('ISSUE', 'FEEDBACK')),
    parent_id    BIGINT NOT NULL,
    from_status  TEXT,
    to_status    TEXT NOT NULL,
    changed_by   BIGINT,
    reason       TEXT,
    changed_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_support_status_history_parent ON support_status_history (parent_type, parent_id, id);

-- ── Response targets (design section 5; proposals the Super Admin can change) ───────────────────────────
-- Business minutes use Mon-Fri 09:00-18:00 IST on NSE trading days (540 minutes a day). P1 runs 24x7.
CREATE TABLE IF NOT EXISTS support_sla_policy (
    priority        TEXT PRIMARY KEY CHECK (priority IN ('P1', 'P2', 'P3', 'P4')),
    label           TEXT NOT NULL,
    response_min    INTEGER NOT NULL CHECK (response_min > 0),
    resolution_min  INTEGER NOT NULL CHECK (resolution_min > 0),
    calendar        TEXT NOT NULL CHECK (calendar IN ('24x7', 'BUSINESS')),
    updated_by      BIGINT,
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);
INSERT INTO support_sla_policy (priority, label, response_min, resolution_min, calendar) VALUES
    ('P1', 'Critical', 15,  120,  '24x7'),
    ('P2', 'High',     30,  480,  'BUSINESS'),
    ('P3', 'Medium',   240, 1080, 'BUSINESS'),
    ('P4', 'Low',      540, 2700, 'BUSINESS')
ON CONFLICT (priority) DO NOTHING;

-- Ticket numbers per month (SI-YYMM-NNNN, FB-YYMM-NNNN), taken with UPDATE ... RETURNING so two at once never clash.
CREATE TABLE IF NOT EXISTS support_ref_counter (
    prefix  TEXT PRIMARY KEY,
    last_no INTEGER NOT NULL
);
INSERT INTO support_ref_counter (prefix, last_no)
SELECT left(ref_no, 7), max(substring(ref_no FROM 9)::int) FROM support_tickets WHERE ref_no ~ '^SI-[0-9]{4}-[0-9]+$' GROUP BY 1
ON CONFLICT (prefix) DO NOTHING;
INSERT INTO support_ref_counter (prefix, last_no)
SELECT left(ref_no, 7), max(substring(ref_no FROM 9)::int) FROM feedback WHERE ref_no ~ '^FB-[0-9]{4}-[0-9]+$' GROUP BY 1
ON CONFLICT (prefix) DO NOTHING;

-- ── Permissions, templates, menu ─────────────────────────────────────────────────────────────────────────
INSERT INTO acl_permissions (code, module, module_label, function, admin_only, sort_order) VALUES
    ('issue_desk.view',       'issue_desk',    'System Issue Desk', 'view',      TRUE,  300),
    ('feedback_desk.view',    'feedback_desk', 'Feedback Desk',   'view',          TRUE,  301),
    ('support_sla.edit',      'support_sla',   'Support SLA',     'edit',          TRUE,  302),
    ('notifications.view',    'notifications', 'Notifications',   'view',          FALSE, 305)
ON CONFLICT (code) DO NOTHING;

INSERT INTO acl_role_permissions (role_code, permission_code) VALUES
    ('ADMIN', 'issue_desk.view'), ('ADMIN', 'feedback_desk.view'),
    ('ADMIN', 'notifications.view'), ('RETAIL', 'notifications.view'), ('STAFF', 'notifications.view'),
    ('INSTITUTE', 'notifications.view'), ('FACILITATOR', 'notifications.view'), ('STUDENT', 'notifications.view')
ON CONFLICT DO NOTHING;

-- The two executives of the design: each sees one queue only.
INSERT INTO acl_role_templates (code, label, description, sort_order) VALUES
    ('ISSUE_DESK',    'System Issue Executive', 'Works the System Issue queue: assign, prioritise, reply, resolve. Cannot open feedback.', 12),
    ('FEEDBACK_DESK', 'Feedback Executive',     'Works the Feedback queue: review, plan, decline with a reason. Cannot open system issues.', 13)
ON CONFLICT (code) DO NOTHING;
INSERT INTO acl_template_permissions (template_code, permission_code) VALUES
    ('ISSUE_DESK', 'issue_desk.view'), ('ISSUE_DESK', 'notifications.view'), ('ISSUE_DESK', 'issues.view'),
    ('FEEDBACK_DESK', 'feedback_desk.view'), ('FEEDBACK_DESK', 'notifications.view'), ('FEEDBACK_DESK', 'feedback.view')
ON CONFLICT DO NOTHING;

INSERT INTO acl_menu_items (menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order) VALUES
    ('notifications', NULL, 'Settings',       'Notifications',  '/notification-center',       'M6 16V11a6 6 0 1112 0v5l2 2H4zM10 21h4', 'notifications.view', FALSE, 5),
    ('my_requests',   NULL, 'Settings',       'My Requests',    '/support/requests',    'M9 5h10M9 12h10M9 19h10M4 5h.01M4 12h.01M4 19h.01', 'notifications.view', FALSE, 6),
    ('issue_desk',    NULL, 'Administration', 'System Issue Desk', '/admin/issue-desk', 'M12 9v4M12 17h.01M10.3 3.9L1.8 18a2 2 0 001.7 3h17a2 2 0 001.7-3L13.7 3.9a2 2 0 00-3.4 0z', 'issue_desk.view', TRUE, 161),
    ('feedback_desk', NULL, 'Administration', 'Feedback Desk',  '/admin/feedback-desk', 'M21 15a2 2 0 01-2 2H7l-4 4V5a2 2 0 012-2h14a2 2 0 012 2z', 'feedback_desk.view', TRUE, 162)
ON CONFLICT (menu_key) DO NOTHING;
