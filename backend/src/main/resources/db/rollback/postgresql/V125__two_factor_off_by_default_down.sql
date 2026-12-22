-- Undo V125: back to asking admins and employees to set up two-factor.
UPDATE application_settings SET setting_value = 'PROMPT', default_value = 'PROMPT'
 WHERE setting_key = 'security.mfa.admin_mode';
DELETE FROM flyway_schema_history WHERE version = '125';
