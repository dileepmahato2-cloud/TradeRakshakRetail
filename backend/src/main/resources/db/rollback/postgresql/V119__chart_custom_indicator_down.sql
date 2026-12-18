-- Undo V119 (Chart, phase 3). Run by hand only, then delete the V119 row from flyway_schema_history.
DROP TABLE IF EXISTS chart_custom_indicator;
