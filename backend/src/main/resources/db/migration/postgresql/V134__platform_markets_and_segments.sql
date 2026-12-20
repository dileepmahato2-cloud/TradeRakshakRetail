-- Phase 3A: which markets and segments this platform offers, as configuration.
--
-- This is deliberately a THIN layer. The brief asks for exchange, market_segment, instrument,
-- trading_calendar and trading_session tables; three of those already exist here under other
-- names and are NOT recreated, because a second copy of the same facts is how they drift apart:
--
--   instrument        -> broker_instruments already holds exchange, exchange_segment, segment,
--                        instrument_type, symbol, isin, expiry_date, strike_price, option_type,
--                        lot_size and tick_size per broker feed. It stays the instrument master.
--   trading_calendar  -> market_holidays already holds the NSE holiday calendar.
--   trading_session   -> folded into market_segment below. A segment has one regular session, so
--                        a separate table would have been one row per segment and nothing more.
--
-- What genuinely did not exist is the answer to "which exchanges and segments is this platform
-- allowed to work in, and which of those can actually be scanned yet". Until now that answer was
-- two hard-coded Java constants: TimeframeRegistryService.SEGMENTS and
-- RuleScanService.FUTURES_SCANS_READY. They are seeded below exactly as they stood, so the
-- platform behaves identically the moment this runs; what changes is that a Super Admin can now
-- see and change them without a build.
--
-- Additive only: two new tables, no existing table touched, no column altered or dropped.
-- Reversible: db/rollback/postgresql/V134__platform_markets_and_segments_down.sql.

CREATE TABLE IF NOT EXISTS exchange (
    code        TEXT PRIMARY KEY,
    name        TEXT        NOT NULL,
    country     TEXT        NOT NULL DEFAULT 'IN',
    currency    TEXT        NOT NULL DEFAULT 'INR',
    timezone    TEXT        NOT NULL DEFAULT 'Asia/Kolkata',
    is_enabled  BOOLEAN     NOT NULL DEFAULT FALSE,
    note        TEXT,
    sort_order  INTEGER     NOT NULL DEFAULT 100,
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_by  TEXT
);

COMMENT ON TABLE  exchange            IS 'Markets this platform may work in. Only is_enabled ones are offered anywhere.';
COMMENT ON COLUMN exchange.is_enabled IS 'Super Admin switch. Disabled exchanges are listed with their note, never hidden.';

CREATE TABLE IF NOT EXISTS market_segment (
    id            BIGSERIAL   PRIMARY KEY,
    exchange_code TEXT        NOT NULL REFERENCES exchange(code),
    code          TEXT        NOT NULL,
    label         TEXT        NOT NULL,
    is_enabled    BOOLEAN     NOT NULL DEFAULT FALSE,
    scans_ready   BOOLEAN     NOT NULL DEFAULT FALSE,
    supports_fno  BOOLEAN     NOT NULL DEFAULT FALSE,
    session_open  TEXT        NOT NULL DEFAULT '09:15',
    session_close TEXT        NOT NULL DEFAULT '15:30',
    note          TEXT,
    sort_order    INTEGER     NOT NULL DEFAULT 100,
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_by    TEXT,
    UNIQUE (exchange_code, code)
);

COMMENT ON COLUMN market_segment.is_enabled  IS 'Whether the platform works in this segment at all.';
COMMENT ON COLUMN market_segment.scans_ready IS 'Whether a scan can be RUN here yet. Enabled but not ready is offered and refused with note.';
COMMENT ON COLUMN market_segment.note        IS 'Shown to the user when the segment cannot be picked or cannot be run.';

CREATE INDEX IF NOT EXISTS ix_market_segment_enabled ON market_segment (exchange_code, is_enabled);

-- NSE is the only market this platform is live in. The rest are listed, disabled, with the reason,
-- so the screen shows what the platform is capable of rather than pretending they do not exist.
INSERT INTO exchange (code, name, country, currency, timezone, is_enabled, note, sort_order) VALUES
    ('NSE',    'National Stock Exchange of India', 'IN', 'INR', 'Asia/Kolkata', TRUE,  NULL,                                                  10),
    ('BSE',    'BSE Limited',                      'IN', 'INR', 'Asia/Kolkata', FALSE, 'No BSE feed is connected yet.',                       20),
    ('MCX',    'Multi Commodity Exchange',         'IN', 'INR', 'Asia/Kolkata', FALSE, 'No commodity feed is connected yet.',                 30),
    ('NYSE',   'New York Stock Exchange',          'US', 'USD', 'America/New_York', FALSE, 'Foreign markets are not licensed on this plan.',  40),
    ('NASDAQ', 'Nasdaq Stock Market',              'US', 'USD', 'America/New_York', FALSE, 'Foreign markets are not licensed on this plan.',  50),
    ('CRYPTO', 'Crypto venues',                    'XX', 'USD', 'UTC',          FALSE, 'Not offered. Crypto is outside this platform''s scope.', 60)
ON CONFLICT (code) DO NOTHING;

-- Seeded to match the constants this replaces, so nothing changes on the day it runs:
--   SEGMENTS            = CASH, FUTURES          -> both enabled on NSE
--   FUTURES_SCANS_READY = false                  -> NSE FUTURES has scans_ready FALSE and the note
--                                                   RuleScanService.FUTURES_NOT_READY used to carry
INSERT INTO market_segment (exchange_code, code, label, is_enabled, scans_ready, supports_fno, session_open, session_close, note, sort_order) VALUES
    ('NSE', 'CASH',     'cash',     TRUE,  TRUE,  FALSE, '09:15', '15:30', NULL, 10),
    ('NSE', 'FUTURES',  'futures',  TRUE,  FALSE, TRUE,  '09:15', '15:30',
        'Futures candles are stored, but futures scans are not available yet. Run the scan in the cash segment.', 20),
    ('NSE', 'OPTIONS',  'options',  FALSE, FALSE, TRUE,  '09:15', '15:30', 'Option scans are not built yet.', 30),
    ('NSE', 'CURRENCY', 'currency', FALSE, FALSE, TRUE,  '09:00', '17:00', 'No currency feed is connected yet.', 40),
    ('BSE', 'CASH',     'cash',     FALSE, FALSE, FALSE, '09:15', '15:30', 'No BSE feed is connected yet.', 50),
    ('MCX', 'COMMODITY','commodity',FALSE, FALSE, TRUE,  '09:00', '23:30', 'No commodity feed is connected yet.', 60)
ON CONFLICT (exchange_code, code) DO NOTHING;
