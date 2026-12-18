-- Undo V124, then delete the V124 row from flyway_schema_history. Outbox rows without a user must be
-- removed before user_id can be NOT NULL again.
DELETE FROM acl_menu_items WHERE menu_key IN ('registrations', 'demo_desk');
DELETE FROM acl_user_permissions WHERE permission_code IN (SELECT code FROM acl_permissions WHERE module IN ('registrations', 'demo_desk'));
DELETE FROM acl_role_permissions WHERE permission_code IN (SELECT code FROM acl_permissions WHERE module IN ('registrations', 'demo_desk'));
DELETE FROM acl_template_permissions WHERE permission_code IN (SELECT code FROM acl_permissions WHERE module IN ('registrations', 'demo_desk'));
DELETE FROM acl_permissions WHERE module IN ('registrations', 'demo_desk');
DROP TABLE IF EXISTS demo_booking_draft;
DROP TABLE IF EXISTS demo_booking;
DROP TABLE IF EXISTS otp_code;
DROP TABLE IF EXISTS reg_attempt;
DELETE FROM notification_delivery_log WHERE user_id IS NULL;
ALTER TABLE notification_delivery_log ALTER COLUMN user_id SET NOT NULL;
