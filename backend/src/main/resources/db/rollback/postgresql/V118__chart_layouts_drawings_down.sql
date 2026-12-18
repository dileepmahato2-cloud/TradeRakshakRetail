-- Undo V118 (Chart, phase 2). Run by hand only, then delete the V118 row from flyway_schema_history.
DROP TABLE IF EXISTS chart_drawing;
DROP TABLE IF EXISTS chart_layout;
