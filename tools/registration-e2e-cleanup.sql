-- Removes the rows tools/registration-e2e.mjs writes (emails @e2e.reg.local). Local database only.
-- The audit log is append-only and keeps its rows; they name only test addresses.
BEGIN;
DELETE FROM otp_code WHERE purpose = 'REGISTER' AND owner_id IN (SELECT id FROM reg_attempt WHERE email LIKE '%@e2e.reg.local');
DELETE FROM otp_code WHERE purpose IN ('DEMO_BOOK', 'DEMO_MANAGE') AND owner_id IN (SELECT id FROM demo_booking_draft WHERE email LIKE '%@e2e.reg.local' OR email IS NULL);
DELETE FROM demo_booking_draft WHERE email LIKE '%@e2e.reg.local' OR booking_id IN (SELECT id FROM demo_booking WHERE email LIKE '%@e2e.reg.local');
DELETE FROM demo_booking WHERE email LIKE '%@e2e.reg.local';
DELETE FROM notification_delivery_log WHERE recipient LIKE '%@e2e.reg.local' OR user_id IN (SELECT id FROM users WHERE email LIKE '%@e2e.reg.local');
DELETE FROM users WHERE email LIKE '%@e2e.reg.local';
DELETE FROM reg_attempt WHERE email LIKE '%@e2e.reg.local';
COMMIT;
