-- White label (design v5 11.1): brand-setup employees work on their assigned institutes only, and an Institute
-- Admin may brand their own institute only when white label is included for it.
--
-- Which institute plans include white label is not in any table (institutions.subscription_plan is one free-text
-- value), so it is a per-institute switch the Super Admin sets. Institutes that already have a brand keep it;
-- every other institute starts with it off.

ALTER TABLE institutions ADD COLUMN IF NOT EXISTS white_label_allowed BOOLEAN NOT NULL DEFAULT FALSE;
UPDATE institutions SET white_label_allowed = TRUE
 WHERE id = 1 OR id IN (SELECT DISTINCT COALESCE(institution_id, 1) FROM brand_version);

-- Institutes assigned to a platform login (design v5 section 3: employees "optionally limited to named institutes").
-- Brand-setup staff with no row here may brand no institute; an Admin with no row is not limited.
CREATE TABLE IF NOT EXISTS acl_user_institutes (
    user_id        BIGINT      NOT NULL REFERENCES users(id),
    institution_id BIGINT      NOT NULL REFERENCES institutions(id),
    granted_by     BIGINT      NOT NULL,
    granted_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, institution_id)
);
