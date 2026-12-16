-- Notification centre, design v5 section 12: email and SMS beside the in-app bell, preferences by
-- category and channel, quiet hours, dedupe, retry with growing waits, flood limit, delivery log.
-- No second notification table: the in-app notice and each external send are rows of the existing
-- notification_delivery_log (channel IN_APP, EMAIL, SMS). Addresses and quiet hours stay in the
-- existing user_notification_channels; only the per-category choice is new.

ALTER TABLE notification_delivery_log ADD COLUMN IF NOT EXISTS category        VARCHAR(20);
ALTER TABLE notification_delivery_log ADD COLUMN IF NOT EXISTS dedupe_key      VARCHAR(200);
ALTER TABLE notification_delivery_log ADD COLUMN IF NOT EXISTS attempts        INTEGER NOT NULL DEFAULT 0;
ALTER TABLE notification_delivery_log ADD COLUMN IF NOT EXISTS next_attempt_at TIMESTAMPTZ;
ALTER TABLE notification_delivery_log ADD COLUMN IF NOT EXISTS notice_id       BIGINT;   -- the IN_APP row an EMAIL/SMS row belongs to

CREATE INDEX IF NOT EXISTS idx_ndl_queue  ON notification_delivery_log (next_attempt_at) WHERE status = 'QUEUED';
CREATE INDEX IF NOT EXISTS idx_ndl_dedupe ON notification_delivery_log (user_id, dedupe_key) WHERE dedupe_key IS NOT NULL;

-- One row per person and category they changed; a missing row means the category's default.
-- SECURITY rows are refused by the server: security alerts cannot be switched off.
CREATE TABLE IF NOT EXISTS notification_pref (
    user_id    BIGINT      NOT NULL,
    category   VARCHAR(20) NOT NULL,
    email      BOOLEAN     NOT NULL,
    sms        BOOLEAN     NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, category)
);

INSERT INTO acl_permissions (code, module, module_label, function, admin_only, sort_order) VALUES
    ('notification_delivery.view', 'notification_delivery', 'Notification Delivery Log', 'view', TRUE, 306)
ON CONFLICT (code) DO NOTHING;
INSERT INTO acl_role_permissions (role_code, permission_code) VALUES ('ADMIN', 'notification_delivery.view')
ON CONFLICT DO NOTHING;
