-- Undoes V142: drops only what V142 added.
DELETE FROM acl_menu_items WHERE menu_key IN ('fno_volume_screen', 'fno_short_backtest');
DROP TABLE IF EXISTS fno_sbt_trade;
DROP TABLE IF EXISTS fno_sbt_result;
DROP TABLE IF EXISTS fno_sbt_run;
DROP TABLE IF EXISTS fno_sbt_draft;
DROP TABLE IF EXISTS fno_sbt_config;
DELETE FROM flyway_schema_history WHERE version = '142';
