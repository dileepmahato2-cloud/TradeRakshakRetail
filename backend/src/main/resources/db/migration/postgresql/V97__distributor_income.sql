-- Phase 9: distributor network and income.
--   * distributor_node replaces the agent levels: levels 1 to 3, each with a referral code. Rows of the old agents table
--     and logins whose role is agent_l1..agent_l3 are brought in here (the old tables are left as they were).
--   * income_rule: dated, per product, event and level; percent or fixed; cap; hold days. A rule is never edited:
--     it is closed with an end date and a new one added. One row per level is the split of a sale up the chain.
--   * income_entry: what each distributor earned (sale, renewal, other). Entries are never changed or deleted;
--     a correction is a REVERSAL entry pointing at the original.
--   * other_income: needs approval by a second person.
--   * income_statement: issued once per distributor and period, never changed; TDS by a dated tds_rule.

CREATE TABLE IF NOT EXISTS distributor_node (
    id              BIGSERIAL PRIMARY KEY,
    user_id         BIGINT      NOT NULL UNIQUE REFERENCES users(id),
    parent_id       BIGINT      REFERENCES distributor_node(id),
    level           SMALLINT    NOT NULL CHECK (level BETWEEN 1 AND 3),
    referral_code   VARCHAR(12) NOT NULL UNIQUE,
    status          VARCHAR(12) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'SUSPENDED', 'CLOSED')),
    pan_verified    BOOLEAN     NOT NULL DEFAULT FALSE,
    legacy_agent_id BIGINT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    created_by      BIGINT,
    CHECK ((level = 1 AND parent_id IS NULL) OR (level > 1 AND parent_id IS NOT NULL)),
    CHECK (parent_id IS NULL OR parent_id <> id)
);
CREATE INDEX IF NOT EXISTS ix_distributor_node_parent ON distributor_node (parent_id);

CREATE TABLE IF NOT EXISTS income_rule (
    id           BIGSERIAL PRIMARY KEY,
    product_code VARCHAR(40)   NOT NULL,
    event        VARCHAR(10)   NOT NULL CHECK (event IN ('SALE', 'RENEWAL')),
    level        SMALLINT      NOT NULL CHECK (level BETWEEN 1 AND 3),
    basis        VARCHAR(8)    NOT NULL CHECK (basis IN ('PERCENT', 'FIXED')),
    value        NUMERIC(12,4) NOT NULL CHECK (value >= 0),
    cap_amount   NUMERIC(14,2) CHECK (cap_amount IS NULL OR cap_amount >= 0),
    hold_days    INTEGER       NOT NULL DEFAULT 0 CHECK (hold_days BETWEEN 0 AND 365),
    valid_from   DATE          NOT NULL,
    valid_to     DATE,
    note         TEXT,
    created_at   TIMESTAMPTZ   NOT NULL DEFAULT now(),
    created_by   BIGINT,
    CHECK (valid_to IS NULL OR valid_to >= valid_from),
    CHECK (basis <> 'PERCENT' OR value <= 100)
);
CREATE INDEX IF NOT EXISTS ix_income_rule_lookup ON income_rule (product_code, event, level, valid_from);

CREATE TABLE IF NOT EXISTS tds_rule (
    id              BIGSERIAL PRIMARY KEY,
    section         VARCHAR(12)   NOT NULL,
    rate_pct        NUMERIC(5,2)  NOT NULL CHECK (rate_pct BETWEEN 0 AND 100),
    rate_no_pan_pct NUMERIC(5,2)  NOT NULL CHECK (rate_no_pan_pct BETWEEN 0 AND 100),
    threshold_fy    NUMERIC(14,2) NOT NULL DEFAULT 0 CHECK (threshold_fy >= 0),
    valid_from      DATE          NOT NULL,
    valid_to        DATE,
    note            TEXT,
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    created_by      BIGINT,
    CHECK (valid_to IS NULL OR valid_to >= valid_from)
);

CREATE TABLE IF NOT EXISTS income_statement (
    id           BIGSERIAL PRIMARY KEY,
    statement_no VARCHAR(24)   NOT NULL UNIQUE,
    node_id      BIGINT        NOT NULL REFERENCES distributor_node(id),
    period_from  DATE          NOT NULL,
    period_to    DATE          NOT NULL,
    fy           VARCHAR(7)    NOT NULL,
    gross        NUMERIC(14,2) NOT NULL,
    tds_rule_id  BIGINT        NOT NULL REFERENCES tds_rule(id),
    tds_rate_pct NUMERIC(5,2)  NOT NULL,
    tds_base     NUMERIC(14,2) NOT NULL,
    tds          NUMERIC(14,2) NOT NULL,
    net          NUMERIC(14,2) NOT NULL,
    entry_count  INTEGER       NOT NULL,
    created_at   TIMESTAMPTZ   NOT NULL DEFAULT now(),
    created_by   BIGINT        NOT NULL,
    CHECK (period_to >= period_from),
    UNIQUE (node_id, period_from, period_to)
);

CREATE TABLE IF NOT EXISTS income_statement_counter (
    fy      VARCHAR(7) PRIMARY KEY,
    last_no INTEGER    NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS other_income (
    id            BIGSERIAL PRIMARY KEY,
    node_id       BIGINT        NOT NULL REFERENCES distributor_node(id),
    amount        NUMERIC(14,2) NOT NULL CHECK (amount > 0),
    reason        TEXT          NOT NULL,
    status        VARCHAR(10)   NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED')),
    requested_by  BIGINT        NOT NULL,
    requested_at  TIMESTAMPTZ   NOT NULL DEFAULT now(),
    decided_by    BIGINT,
    decided_at    TIMESTAMPTZ,
    decision_note TEXT,
    entry_id      BIGINT,
    CHECK (decided_by IS NULL OR decided_by <> requested_by)
);

CREATE TABLE IF NOT EXISTS income_entry (
    id              BIGSERIAL PRIMARY KEY,
    node_id         BIGINT        NOT NULL REFERENCES distributor_node(id),
    kind            VARCHAR(10)   NOT NULL CHECK (kind IN ('SALE', 'RENEWAL', 'OTHER', 'REVERSAL')),
    rule_id         BIGINT        REFERENCES income_rule(id),
    seller_node_id  BIGINT        REFERENCES distributor_node(id),
    product_code    VARCHAR(40),
    sale_ref        VARCHAR(80),
    sale_amount     NUMERIC(14,2),
    amount          NUMERIC(14,2) NOT NULL,
    earned_on       DATE          NOT NULL,
    hold_until      DATE          NOT NULL,
    reverses_id     BIGINT        REFERENCES income_entry(id),
    other_income_id BIGINT        REFERENCES other_income(id),
    note            TEXT,
    statement_id    BIGINT        REFERENCES income_statement(id),
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    created_by      BIGINT,
    CHECK ((kind = 'REVERSAL') = (reverses_id IS NOT NULL)),
    CHECK (hold_until >= earned_on)
);
CREATE INDEX IF NOT EXISTS ix_income_entry_node ON income_entry (node_id, statement_id);
-- A sale is booked once per distributor; an entry is reversed at most once.
CREATE UNIQUE INDEX IF NOT EXISTS ux_income_entry_sale ON income_entry (sale_ref, node_id, kind) WHERE sale_ref IS NOT NULL AND kind IN ('SALE', 'RENEWAL');
CREATE UNIQUE INDEX IF NOT EXISTS ux_income_entry_reverses ON income_entry (reverses_id) WHERE reverses_id IS NOT NULL;
ALTER TABLE other_income ADD CONSTRAINT fk_other_income_entry FOREIGN KEY (entry_id) REFERENCES income_entry(id);

-- Entries and statements cannot be changed or deleted; the only update allowed is attaching an entry to a statement once.
CREATE OR REPLACE FUNCTION income_entry_guard() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'income_entry rows are never deleted; add a reversal instead';
    END IF;
    IF OLD.statement_id IS NOT NULL OR NEW.statement_id IS NULL
       OR (to_jsonb(NEW) - 'statement_id') IS DISTINCT FROM (to_jsonb(OLD) - 'statement_id') THEN
        RAISE EXCEPTION 'income_entry rows are never changed; add a reversal instead';
    END IF;
    RETURN NEW;
END $$ LANGUAGE plpgsql;
DROP TRIGGER IF EXISTS trg_income_entry_guard ON income_entry;
CREATE TRIGGER trg_income_entry_guard BEFORE UPDATE OR DELETE ON income_entry FOR EACH ROW EXECUTE FUNCTION income_entry_guard();

CREATE OR REPLACE FUNCTION income_statement_guard() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'income statements are never changed or deleted; corrections go into the next statement as reversals';
END $$ LANGUAGE plpgsql;
DROP TRIGGER IF EXISTS trg_income_statement_guard ON income_statement;
CREATE TRIGGER trg_income_statement_guard BEFORE UPDATE OR DELETE ON income_statement FOR EACH ROW EXECUTE FUNCTION income_statement_guard();

-- ── Bring in the agent levels ───────────────────────────────────────────────
-- Every agent with a login becomes a node, first at level 1; then the agent's parent (or master) is linked, which
-- makes it level 2, and a parent that is itself level 2 makes its children level 3.
INSERT INTO distributor_node (user_id, level, referral_code, legacy_agent_id)
SELECT DISTINCT ON (a.user_id) a.user_id, 1, 'D' || upper(substr(md5(random()::text || a.id::text), 1, 7)), a.id
FROM agents a JOIN users u ON u.id = a.user_id
ORDER BY a.user_id, a.id
ON CONFLICT (user_id) DO NOTHING;

UPDATE distributor_node c SET parent_id = p.id, level = 2
FROM agents a, distributor_node p
WHERE c.legacy_agent_id = a.id
  AND p.legacy_agent_id = COALESCE(a.parent_agent_id, a.master_agent_id)
  AND p.id <> c.id;

UPDATE distributor_node c SET level = 3
FROM distributor_node p
WHERE c.parent_id = p.id AND p.level = 2;

-- Agent logins without an agents row join as level 1 (their upline is not recorded anywhere).
INSERT INTO distributor_node (user_id, level, referral_code)
SELECT u.id, 1, 'D' || upper(substr(md5(random()::text || u.id::text), 1, 7))
FROM users u
WHERE lower(COALESCE(NULLIF(trim(u.user_type), ''), u.role, '')) IN ('agent_l1', 'agent_l2', 'agent_l3', 'agent', 'master_agent')
ON CONFLICT (user_id) DO NOTHING;

-- Those logins are distributors now (role_code follows role); administrators and staff keep their own role.
UPDATE users SET role = 'distributor', user_type = CASE WHEN NULLIF(trim(user_type), '') IS NULL THEN user_type ELSE 'distributor' END
WHERE id IN (SELECT user_id FROM distributor_node) AND role_code IN ('RETAIL');

-- ── Permissions and menu ────────────────────────────────────────────────────
UPDATE acl_roles SET note = 'A distributor of plans and courses, levels 1 to 3.', locked = FALSE WHERE code = 'DISTRIBUTOR';

INSERT INTO acl_permissions (code, module, module_label, function, admin_only, sort_order) VALUES
    ('distributor.view',    'distributor',  'Distributor',  'view',    FALSE, 340),
    ('distribution.edit',    'distribution', 'Distribution', 'edit',    TRUE,  341),
    ('distribution.approve', 'distribution', 'Distribution', 'approve', TRUE,  342)
ON CONFLICT (code) DO NOTHING;
INSERT INTO acl_role_permissions (role_code, permission_code) VALUES
    ('DISTRIBUTOR', 'distributor.view'),
    ('DISTRIBUTOR', 'notifications.view'),
    ('DISTRIBUTOR', 'profile.view'),
    ('DISTRIBUTOR', 'profile.edit'),
    ('ADMIN', 'distribution.edit'),
    ('ADMIN', 'distribution.approve')
ON CONFLICT DO NOTHING;
INSERT INTO acl_menu_items (menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order) VALUES
    ('distribution_admin', NULL, 'Administration', 'Distribution', '/admin/distribution', 'M12 4v4M6 20v-4h12v4M12 8a2 2 0 1 0 0-4 2 2 0 0 0 0 4zM6 16v-4h12v4', 'distribution.edit', TRUE, 340),
    ('distributor_home',   NULL, 'Distributor',    'My Network & Income', '/distributor', 'M12 4v4M6 20v-4h12v4M12 8a2 2 0 1 0 0-4 2 2 0 0 0 0 4zM6 16v-4h12v4', 'distributor.view', FALSE, 341)
ON CONFLICT (menu_key) DO NOTHING;
