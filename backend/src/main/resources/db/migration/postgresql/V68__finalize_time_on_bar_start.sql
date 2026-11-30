-- ---------------------------------------------------------------------------
-- V68: put volbreakout.finalize.time back on a bar start.
--
-- The RSI 45 shortlist is frozen at this time, and the freeze reads an intraday
-- bar to price the entry. Every intraday lookup seeks the first bar at or AFTER
-- the time it is given, so a time that is not a bar start does not fail - it
-- silently resolves forward. At 15:30 it resolves PAST the close, where there
-- is no bar at all, so the freeze had nothing to price against.
--
-- With 1-hour bars the session's starts are 09:15, 10:15, 11:15, 12:15, 13:15,
-- 14:15 and 15:15. The last of those is 15:15, which is also the time the
-- strategy specifies.
--
-- Why a migration rather than a settings change: seeding uses
-- ON CONFLICT(setting_key) DO NOTHING, deliberately, so that a restart never
-- wipes a value somebody set on purpose. That protection also means a wrong
-- value already in the table survives every deployment forever. A migration is
-- the one mechanism that corrects it exactly once, in order, before
-- AppConfigService builds its cache - and is recorded in flyway_schema_history
-- rather than being an untracked edit.
--
-- Deliberately NOT an unconditional overwrite of whatever is there. It changes
-- only the value this fixes, so an operator who has since chosen a different
-- valid bar start - 14:15, say - keeps their choice. Running it twice changes
-- nothing the second time.
-- ---------------------------------------------------------------------------

UPDATE application_settings
   SET setting_value = '15:15',
       updated_at    = CAST(NOW() AS TEXT)
 WHERE setting_key   = 'volbreakout.finalize.time'
   AND setting_value = '15:30';

-- default_value too, so "reset to default" cannot reintroduce the off-bar time.
UPDATE application_settings
   SET default_value = '15:15'
 WHERE setting_key   = 'volbreakout.finalize.time'
   AND default_value = '15:30';

-- A row that is not active is never loaded into the cache, so the strategy would
-- fall back to the code default and the stored value would look ignored. Only
-- ever re-activated for this one key.
UPDATE application_settings
   SET is_active = 1
 WHERE setting_key = 'volbreakout.finalize.time'
   AND COALESCE(is_active, 0) <> 1;
