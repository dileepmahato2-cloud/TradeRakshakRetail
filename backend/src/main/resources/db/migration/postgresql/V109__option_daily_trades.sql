-- Option Strike Price, daily store (owner's request 2026-12-16; replaces the live-only screen of V88).
-- Owner: do not store every option ("the server will not hold this"). Only the qualified contracts are kept:
-- far-month stock options (Feb 2027 while December trades) that traded that day, one row per
-- trade date + stock + expiry + strike + CE/PE. A run again on the same day updates its rows.

CREATE TABLE IF NOT EXISTS option_daily_trade (
    id           BIGSERIAL PRIMARY KEY,
    trade_date   DATE          NOT NULL,
    stock        VARCHAR(40)   NOT NULL,
    expiry       DATE          NOT NULL,
    strike       NUMERIC(12,2) NOT NULL,
    option_type  VARCHAR(2)    NOT NULL CHECK (option_type IN ('CE', 'PE')),
    premium      NUMERIC(14,2),              -- last traded price at the close; null when the broker sent none
    oi           BIGINT,                     -- open interest, in shares as the broker sends it
    volume       BIGINT        NOT NULL,     -- the day's traded quantity, in shares
    lot_size     INTEGER,
    first_trade  BOOLEAN       NOT NULL DEFAULT FALSE,  -- no earlier stored day had a trade in this contract
    broker       VARCHAR(40),
    captured_at  TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uq_option_daily_trade UNIQUE (trade_date, stock, expiry, strike, option_type)
);
CREATE INDEX IF NOT EXISTS idx_option_daily_trade_contract ON option_daily_trade (stock, expiry, strike, option_type, trade_date);

-- One row per trading day: whether that day's capture finished, so a missed or failed day is retried.
CREATE TABLE IF NOT EXISTS option_daily_run (
    trade_date     DATE PRIMARY KEY,
    status         VARCHAR(10)  NOT NULL CHECK (status IN ('RUNNING', 'DONE', 'FAILED')),
    expiry         DATE,
    stocks         INTEGER,
    contracts_seen INTEGER,
    rows_saved     INTEGER,
    attempts       INTEGER      NOT NULL DEFAULT 0,
    error          TEXT,
    started_at     TIMESTAMPTZ,
    finished_at    TIMESTAMPTZ
);

-- "Sell" out of the section's name: the screen is for education and recommends no trade.
UPDATE acl_menu_items SET label = 'F&O Volume' WHERE menu_key = 'fno_signals' AND label = 'F&O Volume Sell';
UPDATE acl_permissions SET module_label = 'F&O Volume' WHERE module = 'fno_signals' AND module_label = 'F&O Volume Sell';
