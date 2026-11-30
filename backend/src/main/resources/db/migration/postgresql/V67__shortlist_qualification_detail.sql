-- ---------------------------------------------------------------------------
-- V67: record WHY a stock was finalized, and WHEN its prices were read.
--
-- volbreakout_shortlist stored the outcome of the 15:15 selection but not the
-- evidence behind it. Two consequences the spec calls out directly:
--
--   * The stochastic crossover is a mandatory entry condition and one of the
--     columns "Yesterday Qualified Stocks" must show, yet %K and %D were
--     computed at selection time and then discarded. Reading them back later
--     meant recomputing them from today's bars - which answers a different
--     question than "what did they read when this stock was chosen".
--
--   * Every price carried an implied timestamp. "Entry @ Close" meant 15:15
--     because the scheduler usually fires then, not because anything recorded
--     it. A finalize replayed for a past date, or one that ran late, produced
--     a row indistinguishable from an on-time one.
--
-- Nothing is dropped or rewritten; every column is additive and nullable, so
-- rows written before this migration keep reading exactly as they did.
-- ---------------------------------------------------------------------------

ALTER TABLE volbreakout_shortlist
    -- The four stochastic readings AS THEY STOOD at selection. Previous %K/%D are
    -- stored beside current ones because the crossover is defined by the pair:
    -- prev %K <= prev %D AND %K > %D. Without the previous pair the stored row
    -- cannot show that the cross was genuine rather than a position.
    ADD COLUMN IF NOT EXISTS stoch_k            DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS stoch_d            DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS stoch_k_prev       DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS stoch_d_prev       DOUBLE PRECISION,

    -- Qualified / Pending / Not Qualified. A stock held back for missing data is
    -- NOT a stock that failed, and collapsing the two is what made an outage read
    -- as a result on 2026-11-27.
    ADD COLUMN IF NOT EXISTS qualification_status TEXT,

    -- The moment the entry price was actually captured, from the clock, not from
    -- the configured finalize time. These differ whenever a finalize is replayed
    -- or runs late, and the spec requires the real timestamp be retained.
    ADD COLUMN IF NOT EXISTS entry_captured_at  TEXT,

    -- The market-data timestamp the entry price itself carried - the session the
    -- quote belongs to, as the provider reported it. Null when the provider gave
    -- none: an assumed timestamp is worse than an absent one.
    ADD COLUMN IF NOT EXISTS price_as_of        TEXT;

COMMENT ON COLUMN volbreakout_shortlist.qualification_status IS
    'Qualified | Pending | Not Qualified. Pending means a mandatory condition could not be '
    'evaluated for want of data, never that the stock failed it.';

COMMENT ON COLUMN volbreakout_shortlist.entry_captured_at IS
    'Wall-clock moment the entry price was read. May differ from the configured finalize time '
    'when the run was replayed or delayed; the real value is kept rather than the assumed one.';
