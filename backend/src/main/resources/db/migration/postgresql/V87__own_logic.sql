-- Phase 5: a person's own logic belongs to that person, and can be kept daily at 3:15 PM.

ALTER TABLE scanner_strategies ADD COLUMN IF NOT EXISTS track_daily BOOLEAN NOT NULL DEFAULT FALSE;
-- A strategy whose stocks were kept is hidden when its owner deletes it, so the kept days still have a name.
ALTER TABLE scanner_strategies ADD COLUMN IF NOT EXISTS deleted_at TIMESTAMP;
CREATE INDEX IF NOT EXISTS ix_scanner_strategies_tracked ON scanner_strategies (user_id) WHERE track_daily AND deleted_at IS NULL;

-- One row per tracked strategy per trading day: tells "nothing matched" from "could not be checked".
CREATE TABLE IF NOT EXISTS scanner_tracking_runs (
    strategy_id  BIGINT NOT NULL,
    run_date     DATE NOT NULL,
    status       TEXT NOT NULL CHECK (status IN ('DONE', 'LATE', 'FAILED')),
    stored_count INTEGER NOT NULL DEFAULT 0,
    note         TEXT,
    recorded_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (strategy_id, run_date)
);

-- Logic from before owners were recorded belongs to the super admin, and nothing is shared with everyone.
UPDATE strategies SET user_id = 1 WHERE user_id IS NULL OR NOT EXISTS (SELECT 1 FROM users u WHERE u.id = strategies.user_id);
UPDATE strategies SET is_public = 0, is_marketplace = 0 WHERE COALESCE(is_public, 0) <> 0 OR COALESCE(is_marketplace, 0) <> 0;
UPDATE scanners SET is_public = 0 WHERE is_public = 1 AND COALESCE(is_template, 0) <> 1;
UPDATE marketplace_listings SET status = 'withdrawn' WHERE status IN ('approved', 'pending');

-- The platform's own name was stored with a garbled trade mark sign.
UPDATE institutions SET name = replace(name, U&'\00E2\201E\00A2', U&'\2122') WHERE name LIKE '%' || U&'\00E2\201E\00A2' || '%';
