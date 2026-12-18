-- Undo V120 (Chart, phases 4 to 6). Run by hand only, then delete the V120 row from flyway_schema_history.
DROP TABLE IF EXISTS chart_alert_sent;
DROP TABLE IF EXISTS chart_alert;
DROP TRIGGER IF EXISTS trg_chart_marker_rule_drop_alerts ON chart_marker_rule;
DROP FUNCTION IF EXISTS chart_marker_rule_drop_alerts();
DROP TABLE IF EXISTS chart_marker_rule;
