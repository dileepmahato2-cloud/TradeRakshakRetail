-- A Telegram post stored in demo mode (outbox only) blocked the real post of the same list after live sending
-- was switched on: the "post once" index counted demo rows too, so today's list could never really be sent.
-- Now a list is posted once in demo and once for real. The demo flag is set when the row is created.
DROP INDEX IF EXISTS idx_ndl_telegram_once;
CREATE UNIQUE INDEX IF NOT EXISTS idx_ndl_telegram_once
    ON notification_delivery_log (dedupe_key, demo)
    WHERE channel = 'TELEGRAM' AND dedupe_key IS NOT NULL AND status <> 'FAILED';
