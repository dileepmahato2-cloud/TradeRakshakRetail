-- Live NSE index bars (NIFTY, BANKNIFTY, NIFTY 500, sector indices ...).
--
-- Indices were not stored during the live session at all: the feed subscribed equities only.
-- They get their own table rather than rows in broker_market_candles because roughly 60 queries
-- read that table by candle_mode and trade_date alone - universe lists, coverage counts, the gap
-- detector, data-quality checks - and every one of them would start treating "NIFTY 500" as a
-- stock. This is not a second copy of anything: these bars exist nowhere else.
--
-- Same columns and the same conflict key as broker_market_candles, so the live aggregator writes
-- both with one statement shape and a reader can UNION them when it really wants both.
--
-- Volume: Dhan sends no traded volume for an index, so live index bars carry volume NULL
-- (unmeasured), never 0. The official daily close WITH volume and turnover comes from NSE's
-- all-index file into index_data (IndexHistoryFetchService), fetched automatically after close.

CREATE TABLE IF NOT EXISTS broker_index_candles (
    id                   BIGSERIAL PRIMARY KEY,
    broker_name          TEXT NOT NULL,
    data_type            TEXT,
    exchange             TEXT,
    exchange_segment     TEXT,
    segment              TEXT,
    instrument_type      TEXT,
    broker_security_id   TEXT NOT NULL,
    symbol               TEXT,
    trading_symbol       TEXT,
    candle_mode          TEXT NOT NULL,
    interval_minutes     INTEGER,
    interval_key         INTEGER NOT NULL DEFAULT 0,
    candle_time          TEXT NOT NULL,
    trade_date           TEXT,
    open                 REAL,
    high                 REAL,
    low                  REAL,
    close                REAL,
    volume               REAL,
    total_volume         REAL,
    source               TEXT,
    created_at           TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at           TIMESTAMP,
    CONSTRAINT broker_index_candles_key
        UNIQUE (broker_name, broker_security_id, exchange_segment, candle_mode, interval_key, candle_time)
);

CREATE INDEX IF NOT EXISTS idx_bic_symbol_date ON broker_index_candles (symbol, trade_date DESC);
CREATE INDEX IF NOT EXISTS idx_bic_trade_date  ON broker_index_candles (trade_date);
