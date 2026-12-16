-- Undoes V94__strategy_builder_v2.sql. Flyway does not run this: it is run by hand, with the
-- application stopped and the previous build ready to start.
--
--   psql -v ON_ERROR_STOP=1 -d traderakshak -f V94__strategy_builder_v2_down.sql
--
-- It refuses while anyone has a strategy saved, because they would be gone for good. After a backup,
-- say so first:
--
--   psql -v ON_ERROR_STOP=1 -d traderakshak -c "SET sb.delete_strategies = 'yes'" -f V94__strategy_builder_v2_down.sql
--
-- Usually there is no need for it: turning feature.strategy_builder_v2 off hides the module and keeps
-- everything, and the previous build runs with these tables present.

BEGIN;

DO $$
DECLARE n BIGINT;
BEGIN
    SELECT COUNT(*) INTO n FROM strategy;
    IF n > 0 AND COALESCE(current_setting('sb.delete_strategies', true), '') <> 'yes' THEN
        RAISE EXCEPTION '% saved strategies would be deleted. Back up, then SET sb.delete_strategies = ''yes''.', n;
    END IF;
END $$;

DROP TABLE paper_trade;
DROP TABLE paper_session;
DROP TABLE backtest_trade;
DROP TABLE backtest_run;
DROP TABLE optimization_job;
ALTER TABLE strategy DROP CONSTRAINT fk_strategy_current_version;
DROP TABLE strategy_version;
DROP TABLE strategy;
DROP FUNCTION strategy_version_is_final();

-- So the migration runs again the next time a build that has it starts.
DELETE FROM flyway_schema_history WHERE version = '89';

COMMIT;
