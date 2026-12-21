-- Undoes V137. Drops the three Attention Alert tables; nothing else was touched, so nothing
-- else needs putting back. Results are evaluation output and are rebuilt by the next run.
DROP INDEX IF EXISTS idx_attention_result_user_open;
DROP TABLE IF EXISTS attention_alert_result;
DROP TABLE IF EXISTS attention_alert_rule_version;
DROP TABLE IF EXISTS attention_alert_rule;
