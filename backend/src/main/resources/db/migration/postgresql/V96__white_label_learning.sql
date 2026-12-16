-- Phase 7: white label (design v5 section 11) and institute learning (section 17).
-- Learning reuses the V5/V6 teaching tables (courses, course_topics as modules, lessons, batches, enrollments,
-- live_classes, quizzes, quiz_questions, quiz_attempts, certificates, lesson_progress, student_fee_payments):
-- one master table each, no second copies. tenant_branding (V5, never used) is left alone: brand_version holds
-- every version, the published one included, so there is one place a brand lives.

-- ── White label ─────────────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS brand_version (
    id              BIGSERIAL PRIMARY KEY,
    institution_id  BIGINT,                         -- NULL = the platform default
    version_no      INTEGER NOT NULL,               -- 0 = the working draft
    status          TEXT NOT NULL CHECK (status IN ('DRAFT', 'PUBLISHED', 'ARCHIVED')),
    payload         JSONB NOT NULL,
    note            TEXT,
    created_by      BIGINT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_by    BIGINT,
    published_at    TIMESTAMPTZ
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_brand_version_no ON brand_version (COALESCE(institution_id, 0), version_no);
CREATE UNIQUE INDEX IF NOT EXISTS ux_brand_one_live ON brand_version (COALESCE(institution_id, 0)) WHERE status = 'PUBLISHED';

-- Logos and favicons, re-encoded on upload (PNG or JPEG under 200 KB; no SVG).
CREATE TABLE IF NOT EXISTS brand_asset (
    id              BIGSERIAL PRIMARY KEY,
    institution_id  BIGINT,
    kind            TEXT NOT NULL CHECK (kind IN ('LOGO_LIGHT', 'LOGO_DARK', 'FAVICON')),
    mime            TEXT NOT NULL CHECK (mime IN ('image/png', 'image/jpeg')),
    sha256          TEXT NOT NULL,
    bytes           BYTEA NOT NULL,
    width           INTEGER,
    height          INTEGER,
    created_by      BIGINT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Sub-domain now; custom domain after CNAME + TXT proof.
CREATE TABLE IF NOT EXISTS brand_domain (
    id              BIGSERIAL PRIMARY KEY,
    institution_id  BIGINT NOT NULL,
    host            TEXT NOT NULL,
    kind            TEXT NOT NULL CHECK (kind IN ('SUBDOMAIN', 'CUSTOM')),
    status          TEXT NOT NULL CHECK (status IN ('ACTIVE', 'PENDING', 'VERIFIED', 'FAILED', 'DANGLING', 'REMOVED')),
    txt_token       TEXT,
    cname_target    TEXT,
    last_result     TEXT,
    requested_by    BIGINT,
    requested_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    verified_at     TIMESTAMPTZ,
    last_checked_at TIMESTAMPTZ
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_brand_domain_host ON brand_domain (lower(host)) WHERE status <> 'REMOVED';

-- ── Learning additions ──────────────────────────────────────────────────────
ALTER TABLE lessons ADD COLUMN IF NOT EXISTS pdf_url TEXT;
ALTER TABLE quiz_questions ADD COLUMN IF NOT EXISTS chart_symbol TEXT;       -- scenario questions on stored charts (read at the 30-day cut-off)
ALTER TABLE quiz_attempts ADD COLUMN IF NOT EXISTS deadline_at TIMESTAMPTZ;  -- start + time limit, checked by the server

-- Facilitator comments on a student's journal entries (read-only view of the journal).
CREATE TABLE IF NOT EXISTS journal_comment (
    id              BIGSERIAL PRIMARY KEY,
    student_id      BIGINT NOT NULL,
    journal_id      BIGINT,                          -- NULL = a comment on the journal as a whole
    author_id       BIGINT NOT NULL,
    body            TEXT NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS ix_journal_comment_student ON journal_comment (student_id, id DESC);

-- Manual fee records (no gateway): receipt numbers and balance are kept so online payment can attach later.
ALTER TABLE student_fee_payments ADD COLUMN IF NOT EXISTS batch_id BIGINT;
ALTER TABLE student_fee_payments ADD COLUMN IF NOT EXISTS receipt_no TEXT;
ALTER TABLE student_fee_payments ADD COLUMN IF NOT EXISTS fee_due DOUBLE PRECISION;
ALTER TABLE student_fee_payments ADD COLUMN IF NOT EXISTS is_void BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE student_fee_payments ADD COLUMN IF NOT EXISTS void_reason TEXT;
CREATE UNIQUE INDEX IF NOT EXISTS ux_fee_receipt ON student_fee_payments (institution_id, receipt_no) WHERE receipt_no IS NOT NULL;
CREATE TABLE IF NOT EXISTS fee_receipt_counter (
    institution_id  BIGINT NOT NULL,
    year            INTEGER NOT NULL,
    last_no         INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (institution_id, year)
);

CREATE INDEX IF NOT EXISTS ix_enrollments_user ON enrollments (user_id);
CREATE INDEX IF NOT EXISTS ix_enrollments_batch ON enrollments (batch_id);
CREATE INDEX IF NOT EXISTS ix_lesson_progress_user ON lesson_progress (user_id, course_id);

-- ── Permissions and menu ────────────────────────────────────────────────────
INSERT INTO acl_permissions (code, module, module_label, function, admin_only, sort_order) VALUES
    ('white_label.edit',    'white_label', 'White Label',      'edit',   TRUE,  310),
    ('brand.edit',          'brand',       'Institute Brand',  'edit',   FALSE, 311),
    ('learning.view',       'learning',    'Learning',         'view',   FALSE, 320),
    ('learning.edit',       'learning',    'Learning',         'edit',   FALSE, 321),
    ('fees.edit',           'fees',        'Fee Records',      'edit',   FALSE, 325)
ON CONFLICT (code) DO NOTHING;
INSERT INTO acl_role_permissions (role_code, permission_code) VALUES
    ('ADMIN', 'white_label.edit'),
    ('INSTITUTE', 'brand.edit'),
    ('INSTITUTE', 'learning.view'), ('INSTITUTE', 'learning.edit'), ('INSTITUTE', 'fees.edit'),
    ('FACILITATOR', 'learning.view'), ('FACILITATOR', 'learning.edit'),
    ('STUDENT', 'learning.view')
ON CONFLICT DO NOTHING;
INSERT INTO acl_role_templates (code, label, description, sort_order) VALUES
    ('BRAND_SETUP', 'Brand Setup', 'Drafts, previews and publishes institute brands. Domain and "Powered by" stay with the Super Admin.', 60)
ON CONFLICT (code) DO NOTHING;
INSERT INTO acl_template_permissions (template_code, permission_code) VALUES
    ('BRAND_SETUP', 'white_label.edit')
ON CONFLICT DO NOTHING;
INSERT INTO acl_menu_items (menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order) VALUES
    ('white_label_admin', NULL, 'Administration', 'White Label',    '/admin/white-label', 'M4 5h16v4H4zM4 11h10v8H4zM16 11h4v8h-4z', 'white_label.edit',   TRUE,  310),
    ('white_label_inst',  NULL, 'Institute',      'Brand',          '/institute/brand',   'M4 5h16v4H4zM4 11h10v8H4zM16 11h4v8h-4z', 'brand.edit', FALSE, 311),
    ('learning_manage', NULL, 'Learning',       'Courses & Batches', '/learning/manage', 'M4 6l8-3 8 3-8 3zM4 6v6l8 3 8-3V6M12 9v12', 'learning.edit', FALSE, 320),
    ('learning_my',       NULL, 'Learning',       'My Learning',    '/learning',          'M4 19V5h11l5 5v9zM14 5v5h5',              'learning.view',      FALSE, 321),
    ('fee_records',       NULL, 'Learning',       'Fee Records',    '/learning/fees',     'M4 6h16v12H4zM4 10h16M8 15h3',            'fees.edit',        FALSE, 325)
ON CONFLICT (menu_key) DO NOTHING;
