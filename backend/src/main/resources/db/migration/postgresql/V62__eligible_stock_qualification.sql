-- Daily qualification record for Eligible Stocks (0% to 5%).
--
-- One row per stock per trading session, holding the verdict AND the figures it was reached
-- from. The point is that a past session can be read back exactly as it was judged, rather than
-- recomputed from today's prices - a recomputation answers "would this have qualified using what
-- we know now", which is a different question and drifts further from the truth every day.
--
-- Nothing here overwrites a previous session: the key is (user, institution, symbol, date), so a
-- new session adds rows beside the old ones. Re-running the same session updates that session's
-- own row only, which is what makes a re-run idempotent rather than destructive.

CREATE TABLE IF NOT EXISTS eligible_stock_qualification (
    id                      BIGSERIAL PRIMARY KEY,
    user_id                 BIGINT,
    institution_id          BIGINT,

    qualification_date      VARCHAR(10)   NOT NULL,
    symbol                  VARCHAR(64)   NOT NULL,
    stock_name              VARCHAR(255),
    sector                  VARCHAR(128),

    -- Prices the verdict was measured from, stored so the row can be checked later without
    -- needing the candle history it came from.
    previous_close          NUMERIC(18,4),
    current_close           NUMERIC(18,4),
    base_price              NUMERIC(18,4),
    eligibility_return_pct  NUMERIC(10,4),

    daily_rsi14             NUMERIC(10,4),
    prev_month_end_close    NUMERIC(18,4),
    current_month_return_pct NUMERIC(10,4),

    -- Each condition's own verdict, kept apart so a failure can be attributed. A single
    -- "not eligible" flag cannot tell a stock that missed on RSI from one with no month-end
    -- reference price, and those call for different responses.
    existing_conditions_status   VARCHAR(32),
    rsi_condition_status         VARCHAR(32),
    month_return_condition_status VARCHAR(32),
    final_eligibility_status     VARCHAR(32),
    qualification_reason         TEXT,

    created_at              TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at              TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- One verdict per stock per session per owner. Re-running a session corrects that session in
-- place; it never touches another.
CREATE UNIQUE INDEX IF NOT EXISTS ux_esq_owner_symbol_date
    ON eligible_stock_qualification (
        COALESCE(user_id, -1), COALESCE(institution_id, -1), symbol, qualification_date);

-- The read path is "everything that qualified on this date", so the date leads.
CREATE INDEX IF NOT EXISTS ix_esq_date_status
    ON eligible_stock_qualification (qualification_date, final_eligibility_status);

CREATE INDEX IF NOT EXISTS ix_esq_symbol_date
    ON eligible_stock_qualification (symbol, qualification_date DESC);
