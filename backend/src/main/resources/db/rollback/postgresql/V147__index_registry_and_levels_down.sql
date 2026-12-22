-- Undo V147. Index prices in index_data are not touched.
DROP TABLE IF EXISTS sr_levels;
DROP TABLE IF EXISTS sr_calibration;
DROP TABLE IF EXISTS index_registry;
DELETE FROM flyway_schema_history WHERE version = '147';
