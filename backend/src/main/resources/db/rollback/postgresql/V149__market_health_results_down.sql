-- Undo V149.
DROP TABLE IF EXISTS stock_pick;
DROP TABLE IF EXISTS sector_track_record;
DROP TABLE IF EXISTS sector_outlook_snapshot;
DROP TABLE IF EXISTS sector_signal_daily;
DROP TABLE IF EXISTS hs_markers;
DROP TABLE IF EXISTS hs_daily;
DROP TABLE IF EXISTS hs_factor_daily;
DELETE FROM flyway_schema_history WHERE version = '149';
