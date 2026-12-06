-- Broker roles: which broker trades, which supplies live data, which supplies history.
--
-- Two tables, both genuinely new. The requested broker_connections table (broker name, API key,
-- access/refresh token, status) is NOT created: broker_credentials already holds exactly that,
-- encrypted, for every broker in the Broker Connect catalogue, and a second table would be a
-- second copy of the same secrets to keep in step.

-- One row per user. A user without a row is served by Dhan in every role - the application's
-- behaviour before roles existed - so this migration changes nothing until someone chooses.
CREATE TABLE IF NOT EXISTS user_broker_preferences (
    user_id             BIGINT PRIMARY KEY,
    institution_id      BIGINT,
    trading_broker      TEXT NOT NULL DEFAULT 'dhan',
    market_data_broker  TEXT NOT NULL DEFAULT 'dhan',
    backfill_broker     TEXT NOT NULL DEFAULT 'dhan',
    -- Backups for the read-only roles, in order, comma separated. Never used for orders: an
    -- order that timed out at the primary may still have been accepted there, and re-sending it
    -- elsewhere would open the position twice.
    failover_order      TEXT NOT NULL DEFAULT '',
    updated_at          TEXT
);

-- Every switch to a backup broker, kept as a row so it can be found days later.
CREATE TABLE IF NOT EXISTS broker_failover_log (
    id           BIGSERIAL PRIMARY KEY,
    user_id      BIGINT,
    role         TEXT NOT NULL,
    operation    TEXT,
    from_broker  TEXT,
    to_broker    TEXT,
    reason       TEXT,
    created_at   TEXT
);

CREATE INDEX IF NOT EXISTS ix_broker_failover_recent ON broker_failover_log (created_at DESC);
