-- Undo V117. Fails if a list was posted both in demo and for real; delete the demo row first.
DROP INDEX IF EXISTS idx_ndl_telegram_once;
CREATE UNIQUE INDEX IF NOT EXISTS idx_ndl_telegram_once
    ON notification_delivery_log (dedupe_key)
    WHERE channel = 'TELEGRAM' AND dedupe_key IS NOT NULL AND status <> 'FAILED';
