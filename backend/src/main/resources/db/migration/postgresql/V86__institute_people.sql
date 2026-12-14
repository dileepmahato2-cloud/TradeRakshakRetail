-- Phase 4: an institute runs its own facilitators and students.

ALTER TABLE institutions ADD COLUMN IF NOT EXISTS max_facilitators INTEGER NOT NULL DEFAULT 20;
ALTER TABLE institutions ADD COLUMN IF NOT EXISTS can_create_users BOOLEAN NOT NULL DEFAULT TRUE;
-- The first institutes were stored with a number of their own, which the counter does not know about.
SELECT setval(pg_get_serial_sequence('institutions', 'id'), GREATEST((SELECT COALESCE(MAX(id), 1) FROM institutions), (SELECT COALESCE(MAX(institution_id), 1) FROM users), 1));

-- 1. Which facilitator a student belongs to: one at most. Empty: not assigned (any more).
CREATE TABLE IF NOT EXISTS student_facilitator_mapping (
    student_id     BIGINT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    facilitator_id BIGINT REFERENCES users(id) ON DELETE SET NULL,
    institution_id BIGINT NOT NULL,
    changed_by     BIGINT,
    changed_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS ix_sfm_facilitator ON student_facilitator_mapping (facilitator_id);

CREATE TABLE IF NOT EXISTS student_facilitator_mapping_history (
    id               BIGSERIAL PRIMARY KEY,
    student_id       BIGINT NOT NULL,
    from_facilitator BIGINT,
    to_facilitator   BIGINT,
    institution_id   BIGINT NOT NULL,
    changed_by       BIGINT,
    changed_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS ix_sfmh_institute ON student_facilitator_mapping_history (institution_id, id DESC);

-- Whatever code asks: both people are of the same institute, and are what the columns say.
CREATE OR REPLACE FUNCTION sfm_same_institute() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM users WHERE id = NEW.student_id AND role_code = 'STUDENT' AND institution_id = NEW.institution_id) THEN
        RAISE EXCEPTION 'Not a student of this institute.';
    END IF;
    IF NEW.facilitator_id IS NOT NULL AND NOT EXISTS
        (SELECT 1 FROM users WHERE id = NEW.facilitator_id AND role_code = 'FACILITATOR' AND institution_id = NEW.institution_id) THEN
        RAISE EXCEPTION 'Not a facilitator of this institute.';
    END IF;
    RETURN NEW;
END $$;
DROP TRIGGER IF EXISTS trg_sfm_same_institute ON student_facilitator_mapping;
CREATE TRIGGER trg_sfm_same_institute BEFORE INSERT OR UPDATE ON student_facilitator_mapping
    FOR EACH ROW EXECUTE FUNCTION sfm_same_institute();

CREATE OR REPLACE FUNCTION sfm_history() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    old_f BIGINT := CASE WHEN TG_OP = 'INSERT' THEN NULL ELSE OLD.facilitator_id END;
    new_f BIGINT := CASE WHEN TG_OP = 'DELETE' THEN NULL ELSE NEW.facilitator_id END;
BEGIN
    IF old_f IS DISTINCT FROM new_f THEN
        IF TG_OP = 'DELETE' THEN
            INSERT INTO student_facilitator_mapping_history (student_id, from_facilitator, to_facilitator, institution_id) VALUES (OLD.student_id, old_f, NULL, OLD.institution_id);
        ELSE
            INSERT INTO student_facilitator_mapping_history (student_id, from_facilitator, to_facilitator, institution_id, changed_by)
            VALUES (NEW.student_id, old_f, new_f, NEW.institution_id, NEW.changed_by);
        END IF;
    END IF;
    RETURN NULL;
END $$;
DROP TRIGGER IF EXISTS trg_sfm_history ON student_facilitator_mapping;
CREATE TRIGGER trg_sfm_history AFTER INSERT OR UPDATE OR DELETE ON student_facilitator_mapping FOR EACH ROW EXECUTE FUNCTION sfm_history();

-- Someone who moves to another institute or gets another role keeps nobody and belongs to nobody.
CREATE OR REPLACE FUNCTION users_leave_mapping() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.institution_id IS DISTINCT FROM NEW.institution_id OR OLD.role_code IS DISTINCT FROM NEW.role_code THEN
        DELETE FROM student_facilitator_mapping WHERE student_id = NEW.id OR facilitator_id = NEW.id;
    END IF;
    RETURN NULL;
END $$;
DROP TRIGGER IF EXISTS trg_users_leave_mapping ON users;
CREATE TRIGGER trg_users_leave_mapping AFTER UPDATE ON users FOR EACH ROW EXECUTE FUNCTION users_leave_mapping();

-- 2. Permissions and menu. User Hierarchy stays an administrator's screen; institutes get their own.
INSERT INTO acl_permissions (code, module, module_label, function, admin_only, sort_order) VALUES
    ('facilitators.view',   'facilitators', 'Facilitators', 'view',   FALSE, 92),
    ('facilitators.create', 'facilitators', 'Facilitators', 'create', FALSE, 93),
    ('facilitators.edit',   'facilitators', 'Facilitators', 'edit',   FALSE, 94),
    ('students.view',       'students',     'Students',     'view',   FALSE, 95),
    ('students.create',     'students',     'Students',     'create', FALSE, 96),
    ('students.edit',       'students',     'Students',     'edit',   FALSE, 97),
    ('mapping.view',        'mapping',      'Mapping',      'view',   FALSE, 98),
    ('mapping.edit',        'mapping',      'Mapping',      'edit',   FALSE, 99),
    ('my_students.view',    'my_students',  'My Students',  'view',   FALSE, 100)
ON CONFLICT (code) DO NOTHING;
INSERT INTO acl_role_permissions (role_code, permission_code)
SELECT r.role, p.code FROM acl_permissions p
JOIN (VALUES ('ADMIN', 'facilitators'), ('ADMIN', 'students'), ('ADMIN', 'mapping'), ('ADMIN', 'my_students'),
             ('INSTITUTE', 'facilitators'), ('INSTITUTE', 'students'), ('INSTITUTE', 'mapping'), ('FACILITATOR', 'my_students')) AS r(role, module) ON r.module = p.module
ON CONFLICT DO NOTHING;
INSERT INTO acl_role_permissions (role_code, permission_code) VALUES ('FACILITATOR', 'login_activity.view') ON CONFLICT DO NOTHING;
DELETE FROM acl_role_permissions WHERE role_code = 'INSTITUTE' AND permission_code LIKE 'user_hierarchy.%';

INSERT INTO acl_menu_items (menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order) VALUES
    ('facilitators', NULL, 'People',         'Facilitators', '/facilitators', 'M12 12a4 4 0 100-8 4 4 0 000 8zM4 21a8 8 0 0116 0M18 4l2 2 3-3', 'facilitators.view', FALSE, 131),
    ('students',     NULL, 'People',         'Students',     '/students',     'M2 9l10-5 10 5-10 5zM6 11.5V16c0 1.5 2.7 3 6 3s6-1.5 6-3v-4.5M22 9v6', 'students.view', FALSE, 132),
    ('mapping',      NULL, 'People',         'Mapping',      '/mapping',      'M4 6h6M4 12h6M4 18h6M14 6l6 6-6 6', 'mapping.view', FALSE, 133),
    ('my_students',  NULL, 'People',         'My Students',  '/my-students',  'M2 9l10-5 10 5-10 5zM6 11.5V16c0 1.5 2.7 3 6 3s6-1.5 6-3v-4.5M22 9v6', 'my_students.view', FALSE, 134),
    ('institutes',   NULL, 'Access Control', 'Institutes',   '/institutes',   'M3 21h18M5 21V9l7-5 7 5v12M9 21v-6h6v6M9 11h.01M15 11h.01', 'users.view', TRUE, 169)
ON CONFLICT (menu_key) DO NOTHING;
