-- Registration with OTP for Retail and Distributor, and demo booking from the login page (2026-12-18).
--
-- 1. Messages sent before an account exists (verification codes, demo confirmations) have no user,
--    so the outbox accepts rows without one. Existing rows are unchanged.
ALTER TABLE notification_delivery_log ALTER COLUMN user_id DROP NOT NULL;

-- 2. One registration attempt: who is registering and how far they got. The account is created only
--    once both codes are verified and a password is set. Email and mobile are kept only to send the
--    codes and to apply the attempt limits.
CREATE TABLE IF NOT EXISTS reg_attempt (
    id                 BIGSERIAL PRIMARY KEY,
    token_hash         TEXT NOT NULL UNIQUE,          -- the browser holds the token; only its hash is stored
    kind               TEXT NOT NULL CHECK (kind IN ('RETAIL', 'DISTRIBUTOR')),
    full_name          TEXT NOT NULL,
    email              TEXT NOT NULL,
    mobile             TEXT NOT NULL,
    device_id          TEXT,
    referral_code      TEXT,                          -- from a distributor's sign-up link, never typed
    ip                 TEXT,
    email_taken        BOOLEAN NOT NULL DEFAULT FALSE, -- never told to the person registering
    mobile_taken       BOOLEAN NOT NULL DEFAULT FALSE,
    email_verified_at  TIMESTAMPTZ,
    mobile_verified_at TIMESTAMPTZ,
    user_code          TEXT,                          -- RT-xxxxxx / DS-xxxxxx, chosen when both codes are verified
    ref_no             TEXT UNIQUE,                   -- REG-xxxxxx, distributor applications
    user_id            BIGINT,
    decision           TEXT CHECK (decision IN ('PENDING', 'APPROVED', 'REJECTED')),   -- distributor applications
    decided_by         BIGINT,
    decided_at         TIMESTAMPTZ,
    reject_reason      TEXT,
    status             TEXT NOT NULL DEFAULT 'OTP_SENT' CHECK (status IN ('OTP_SENT', 'VERIFIED', 'COMPLETED', 'BLOCKED', 'EXPIRED')),
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_reg_attempt_email ON reg_attempt (lower(email), created_at);
CREATE INDEX IF NOT EXISTS idx_reg_attempt_mobile ON reg_attempt (mobile, created_at);
CREATE INDEX IF NOT EXISTS idx_reg_attempt_device ON reg_attempt (device_id, created_at);
CREATE INDEX IF NOT EXISTS idx_reg_attempt_ip ON reg_attempt (ip, created_at);
CREATE UNIQUE INDEX IF NOT EXISTS uq_reg_attempt_user_code ON reg_attempt (user_code) WHERE user_code IS NOT NULL;

-- 3. One-time codes: 6 digits, 10 minutes, single use, 5 wrong tries, stored only as a keyed hash.
CREATE TABLE IF NOT EXISTS otp_code (
    id          BIGSERIAL PRIMARY KEY,
    purpose     TEXT NOT NULL CHECK (purpose IN ('REGISTER', 'DEMO_BOOK', 'DEMO_MANAGE')),
    owner_id    BIGINT NOT NULL,                      -- reg_attempt.id or demo_booking_draft.id / demo_booking.id
    channel     TEXT NOT NULL CHECK (channel IN ('EMAIL', 'SMS')),
    code_hash   TEXT NOT NULL,
    expires_at  TIMESTAMPTZ NOT NULL,
    attempts    INTEGER NOT NULL DEFAULT 0,
    used_at     TIMESTAMPTZ,
    replaced_at TIMESTAMPTZ,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_otp_owner ON otp_code (purpose, owner_id, channel, created_at);

-- 4. Demo bookings. One live booking per slot: the unique index makes a double booking impossible,
--    whatever two people click at the same moment.
CREATE TABLE IF NOT EXISTS demo_booking (
    id                  BIGSERIAL PRIMARY KEY,
    ref_no              TEXT NOT NULL UNIQUE,
    full_name           TEXT NOT NULL,
    email               TEXT NOT NULL,
    mobile              TEXT NOT NULL,
    mode                TEXT NOT NULL CHECK (mode IN ('ONLINE', 'IN_PERSON')),
    slot_at             TIMESTAMP NOT NULL,            -- India time
    status              TEXT NOT NULL DEFAULT 'REQUESTED' CHECK (status IN ('REQUESTED', 'CONFIRMED', 'COMPLETED', 'NO_SHOW', 'CANCELLED')),
    verified_by         TEXT NOT NULL CHECK (verified_by IN ('EMAIL', 'SMS')),
    assigned_to         BIGINT,
    outcome_note        TEXT,
    device_id           TEXT,
    ip                  TEXT,
    reminder_day_at     TIMESTAMPTZ,
    reminder_hour_at    TIMESTAMPTZ,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_demo_slot_live ON demo_booking (slot_at) WHERE status IN ('REQUESTED', 'CONFIRMED');

-- A booking waiting for its code: becomes a demo_booking when the code is verified.
CREATE TABLE IF NOT EXISTS demo_booking_draft (
    id          BIGSERIAL PRIMARY KEY,
    token_hash  TEXT NOT NULL UNIQUE,
    action      TEXT NOT NULL CHECK (action IN ('BOOK', 'MANAGE')),
    booking_id  BIGINT,                               -- MANAGE: the booking being changed
    full_name   TEXT,
    email       TEXT,
    mobile      TEXT,
    mode        TEXT,
    slot_at     TIMESTAMP,
    channel     TEXT NOT NULL CHECK (channel IN ('EMAIL', 'SMS')),
    device_id   TEXT,
    ip          TEXT,
    verified_at TIMESTAMPTZ,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_demo_draft_ip ON demo_booking_draft (ip, created_at);

-- 5. Permissions and menu. Registrations: approve or reject distributor applications.
--    Demos: Super Admin and Admins see all; an Employee given demo_desk.view sees the demos assigned to them.
INSERT INTO acl_permissions (code, module, module_label, function, admin_only, sort_order) VALUES
    ('registrations.view',    'registrations', 'Registrations: view',            'view',    TRUE, 151),
    ('registrations.approve', 'registrations', 'Registrations: approve or reject','approve', TRUE, 151),
    ('demo_desk.view',        'demo_desk',     'Enquiries and demos: view',      'view',    TRUE, 151),
    ('demo_desk.edit',        'demo_desk',     'Enquiries and demos: update',    'edit',    TRUE, 151)
ON CONFLICT (code) DO NOTHING;
INSERT INTO acl_role_permissions (role_code, permission_code)
SELECT 'ADMIN', code FROM acl_permissions WHERE module IN ('registrations', 'demo_desk')
ON CONFLICT DO NOTHING;
-- Employees see the desk, but only the demos assigned to them (DemoBookingService decides).
INSERT INTO acl_role_permissions (role_code, permission_code) VALUES ('STAFF', 'demo_desk.view')
ON CONFLICT DO NOTHING;

INSERT INTO acl_menu_items (menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order) VALUES
    ('registrations', NULL, 'Administration', 'Registrations',       '/admin/registrations', 'M16 21v-2a4 4 0 00-4-4H6a4 4 0 00-4 4v2M9 11a4 4 0 100-8 4 4 0 000 8M19 8v6M22 11h-6', 'registrations.view', TRUE, 151),
    ('demo_desk',     NULL, 'Administration', 'Enquiries and demos', '/admin/demos',         'M8 2v4M16 2v4M3 10h18M5 4h14a2 2 0 012 2v14a2 2 0 01-2 2H5a2 2 0 01-2-2V6a2 2 0 012-2z', 'demo_desk.view', TRUE, 151)
ON CONFLICT (menu_key) DO NOTHING;
