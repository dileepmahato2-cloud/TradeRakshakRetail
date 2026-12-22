-- Undo V148. Rows loaded into broker_delivery_volumes by the NSE file stay; only the added columns go.
DROP TABLE IF EXISTS mh_backfill_items;
DROP TABLE IF EXISTS mh_job_runs;
DROP TABLE IF EXISTS hs_raw_inputs;
DROP TABLE IF EXISTS participant_oi;
DROP TABLE IF EXISTS industry_classification;
DROP INDEX IF EXISTS ix_bdv_nse_date;
ALTER TABLE broker_delivery_volumes DROP COLUMN IF EXISTS total_trades;
ALTER TABLE broker_delivery_volumes DROP COLUMN IF EXISTS traded_value;
ALTER TABLE broker_delivery_volumes DROP COLUMN IF EXISTS avg_price;
ALTER TABLE broker_delivery_volumes DROP COLUMN IF EXISTS close_price;
ALTER TABLE broker_delivery_volumes DROP COLUMN IF EXISTS low_price;
ALTER TABLE broker_delivery_volumes DROP COLUMN IF EXISTS high_price;
ALTER TABLE broker_delivery_volumes DROP COLUMN IF EXISTS open_price;
ALTER TABLE broker_delivery_volumes DROP COLUMN IF EXISTS prev_close;
ALTER TABLE broker_delivery_volumes DROP COLUMN IF EXISTS series;
DELETE FROM flyway_schema_history WHERE version = '148';
