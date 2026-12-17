-- Telegram alerts (Super Admin only): one bot posting the RSI 45 Volume list frozen at 15:15 to one
-- channel or group each trading day, and a weekly report on Friday evening.
--
-- Settings are one row. The bot token is stored encrypted (SecretCipher, AES-256-GCM, the same key
-- as broker secrets) and never returned: the screen gets its last four characters only.
--
-- Posts are NOT a new table. Each message is a row of the existing notification_delivery_log (the
-- outbox), channel 'TELEGRAM', types TELEGRAM_TEST / TELEGRAM_DAILY / TELEGRAM_WEEKLY. Their retries
-- use status RETRYING, which the email/SMS queue (status QUEUED) never picks up.
-- The stocks themselves are not copied anywhere: the weekly report reads the days that were posted
-- back from the stored 15:15 freeze (volbreakout_shortlist).

CREATE TABLE IF NOT EXISTS telegram_alert_settings (
    id               SMALLINT PRIMARY KEY DEFAULT 1 CHECK (id = 1),
    bot_token_enc    TEXT,
    token_last4      VARCHAR(4),
    channel_link     VARCHAR(200),
    chat_id          VARCHAR(64),
    daily_on         BOOLEAN NOT NULL DEFAULT FALSE,
    weekly_on        BOOLEAN NOT NULL DEFAULT FALSE,
    post_when_empty  BOOLEAN NOT NULL DEFAULT FALSE,
    opening_note     VARCHAR(400) NOT NULL DEFAULT 'This is not a buy or sell call. It is only for education purpose.',
    updated_by       BIGINT,
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);
INSERT INTO telegram_alert_settings (id) VALUES (1) ON CONFLICT (id) DO NOTHING;

-- Never the same message twice: one live row per part of a day's daily alert or week's report.
-- A post that finally FAILED may be sent again.
CREATE UNIQUE INDEX IF NOT EXISTS idx_ndl_telegram_once
    ON notification_delivery_log (dedupe_key)
    WHERE channel = 'TELEGRAM' AND dedupe_key IS NOT NULL AND status <> 'FAILED';
CREATE INDEX IF NOT EXISTS idx_ndl_telegram_retry
    ON notification_delivery_log (next_attempt_at) WHERE channel = 'TELEGRAM' AND status = 'RETRYING';

-- Super Admin only: no role is granted it (the Super Admin holds every permission), and the
-- controller also refuses any other role.
INSERT INTO acl_permissions (code, module, module_label, function, admin_only, sort_order) VALUES
    ('telegram_alerts.edit', 'telegram_alerts', 'Telegram Alerts', 'edit', TRUE, 168)
ON CONFLICT (code) DO NOTHING;

INSERT INTO acl_menu_items (menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order) VALUES
    ('telegram_alerts', NULL, 'Administration', 'Telegram alerts', '/admin/telegram-alerts',
     'M22 2L11 13M22 2l-7 20-4-9-9-4 20-7z', 'telegram_alerts.edit', TRUE, 168)
ON CONFLICT (menu_key) DO NOTHING;
