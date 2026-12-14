-- Chartink-style scanner strategies (Strategy Builder).
-- Kept apart from `strategies`, which Backtest and Auto Trade read in their own format.
CREATE TABLE IF NOT EXISTS scanner_strategies (
    id              BIGSERIAL PRIMARY KEY,
    user_id         BIGINT NOT NULL,
    institution_id  BIGINT NOT NULL DEFAULT 1,
    name            TEXT   NOT NULL,
    description     TEXT,
    universe        TEXT   NOT NULL DEFAULT 'ALL_CASH',
    watchlist_id    BIGINT,
    definition      TEXT   NOT NULL,          -- JSON condition tree
    readable        TEXT,                     -- one-line text, refreshed on every save
    last_run_at     TIMESTAMP,
    last_match_count INTEGER,
    created_at      TIMESTAMP NOT NULL DEFAULT now(),
    updated_at      TIMESTAMP NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_scanner_strategies_user ON scanner_strategies(user_id, updated_at DESC);
