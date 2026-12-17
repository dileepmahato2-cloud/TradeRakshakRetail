-- A Telegram post made while live sending was off is stored in the outbox only. Until now it was marked SENT
-- like a real post, so the history could not tell the two apart once live sending is switched on.
ALTER TABLE notification_delivery_log ADD COLUMN IF NOT EXISTS demo BOOLEAN NOT NULL DEFAULT FALSE;

-- Every Telegram post so far was demo: only the demo sender existed before V113, and V113 added live
-- sending switched off.
UPDATE notification_delivery_log SET demo = TRUE WHERE channel = 'TELEGRAM' AND status = 'SENT';
