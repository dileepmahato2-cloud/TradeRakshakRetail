-- Two-factor sign-in is switched off for every login (owner's decision, 18 Dec 2026).
-- OFF is now a master switch: nobody is asked for a code, required to set it up, or blocked.
-- Existing set-ups in mfa_settings are kept, so they work again as soon as it is switched on.
-- The Super Admin switches it on from the Two-factor sign-in screen (PUT /api/security/two-factor/mode).
UPDATE application_settings
   SET setting_value = 'OFF',
       default_value = 'OFF',
       description   = 'OFF (nobody is asked), PROMPT (admins and employees asked to set it up at every sign-in; '
                    || 'logins that can place real orders or connect a broker are required) or ENFORCE (required for '
                    || 'admins and employees). Only the Super Admin changes it, on the Two-factor sign-in screen.',
       updated_at    = to_char(now(), 'YYYY-MM-DD HH24:MI:SS')
 WHERE setting_key = 'security.mfa.admin_mode';
