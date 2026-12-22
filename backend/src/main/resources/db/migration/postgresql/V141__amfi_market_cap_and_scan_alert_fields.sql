-- V141: the AMFI market-cap list, and the alert settings of the simplified Strategy Builder.
--
-- 1. AMFI publishes, twice a year, every listed company ranked by its six-month average market cap with
--    SEBI's grouping: ranks 1-100 Large cap, 101-250 Mid cap, the rest Small cap. Nothing in the platform
--    held it (stock_master.market_cap_category is empty for every row), so the Strategy Builder's Market
--    cap column had nothing true to show. An administrator uploads AMFI's own file; the newest upload is
--    the list in force. One master table for this feed: nothing is copied into stock_master.

CREATE TABLE IF NOT EXISTS amfi_mcap_list (
    id               BIGSERIAL PRIMARY KEY,
    -- The date AMFI's list is "as on" (the end of its six-month period), as the administrator states it.
    as_on            DATE         NOT NULL,
    file_name        VARCHAR(200),
    rows_count       INTEGER      NOT NULL,
    -- TRUE when the file had no categorisation column and the group was taken from the rank (SEBI's rule).
    category_derived BOOLEAN      NOT NULL DEFAULT FALSE,
    uploaded_by      BIGINT,
    uploaded_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS amfi_mcap (
    list_id      BIGINT       NOT NULL REFERENCES amfi_mcap_list(id) ON DELETE CASCADE,
    rank         INTEGER,
    company_name VARCHAR(300),
    isin         VARCHAR(12)  NOT NULL,
    nse_symbol   VARCHAR(40),
    avg_mcap_cr  NUMERIC(20, 2),
    category     VARCHAR(5)   NOT NULL CHECK (category IN ('LARGE', 'MID', 'SMALL')),
    PRIMARY KEY (list_id, isin)
);

CREATE INDEX IF NOT EXISTS idx_amfi_mcap_nse ON amfi_mcap (list_id, nse_symbol);

-- 2. Scan alert settings (chart_alert, kind 'scan'). Every column has a default that keeps an existing
--    alert doing exactly what it did: reported when a stock newly meets the scan, no end date, no email
--    of its own, any hour.
ALTER TABLE chart_alert ADD COLUMN IF NOT EXISTS name              VARCHAR(60);
-- NEW: a stock is reported on the candle it newly meets the scan (what every alert did until now).
-- EVERY: reported on every closed candle it meets the scan (still once per stock and candle).
ALTER TABLE chart_alert ADD COLUMN IF NOT EXISTS notify_when       VARCHAR(5)  NOT NULL DEFAULT 'NEW';
ALTER TABLE chart_alert ADD COLUMN IF NOT EXISTS active_until      DATE;
ALTER TABLE chart_alert ADD COLUMN IF NOT EXISTS email             BOOLEAN     NOT NULL DEFAULT FALSE;
ALTER TABLE chart_alert ADD COLUMN IF NOT EXISTS market_hours_only BOOLEAN     NOT NULL DEFAULT FALSE;

DO $$ BEGIN
    ALTER TABLE chart_alert ADD CONSTRAINT chart_alert_notify_when_chk CHECK (notify_when IN ('NEW', 'EVERY'));
EXCEPTION WHEN duplicate_object THEN NULL; END $$;
