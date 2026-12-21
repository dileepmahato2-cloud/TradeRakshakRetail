-- Reverses V140__fno_backtest_study.sql. Dropped children first, since each references its parent.
-- Nothing outside these seven tables was created, so nothing outside them is touched.
DROP TABLE IF EXISTS fno_bt_trade;
DROP TABLE IF EXISTS fno_bt_combination;
DROP TABLE IF EXISTS fno_bt_universe_symbol;
DROP TABLE IF EXISTS fno_bt_run;
DROP TABLE IF EXISTS fno_bt_condition;
DROP TABLE IF EXISTS fno_bt_config_param;
DROP TABLE IF EXISTS fno_bt_config;
