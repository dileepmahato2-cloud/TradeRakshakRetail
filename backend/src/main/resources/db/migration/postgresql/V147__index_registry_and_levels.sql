-- Support and resistance for every NSE index (Prompt 4, Part B).
--
-- index_registry: every index that appears in NSE's daily index close file. Rows are added by the
-- application (IndexRegistryService) from index_data, which already holds those closes; the prices
-- themselves are NOT copied here. MCX and GLOBAL rows can be added once a price source exists.
CREATE TABLE IF NOT EXISTS index_registry (
    code             VARCHAR(80) PRIMARY KEY,          -- index_data.symbol, e.g. NIFTY50
    display_name     VARCHAR(200) NOT NULL,            -- NSE name, e.g. Nifty 50
    grp              VARCHAR(10)  NOT NULL DEFAULT 'NSE' CHECK (grp IN ('NSE','MCX','GLOBAL')),
    category         VARCHAR(20)  CHECK (category IN ('BROAD','SECTORAL','THEMATIC','STRATEGY','FIXED_INCOME')),
    asset_class      VARCHAR(20)  NOT NULL DEFAULT 'NSE_INDEX',
    exchange         VARCHAR(10)  NOT NULL DEFAULT 'NSE',
    currency         VARCHAR(5)   NOT NULL DEFAULT 'INR',
    tick_size        DOUBLE PRECISION NOT NULL DEFAULT 0.05,
    auto_registered  BOOLEAN NOT NULL DEFAULT TRUE,
    first_seen       DATE,
    hidden           BOOLEAN NOT NULL DEFAULT FALSE,   -- hidden from the picker; history is kept
    hidden_by        BIGINT,
    hidden_at        TIMESTAMP,
    hidden_reason    VARCHAR(300),
    active           BOOLEAN NOT NULL DEFAULT TRUE,
    created_at       TIMESTAMP NOT NULL DEFAULT now()
);

-- Walk-forward hold rates per bucket (docs/04). scope = an index code, or NSE_INDEX for the pool.
CREATE TABLE IF NOT EXISTS sr_calibration (
    version   VARCHAR(20)  NOT NULL,                   -- calendar month, e.g. 2026-12
    scope     VARCHAR(80)  NOT NULL,
    bucket    VARCHAR(60)  NOT NULL,                   -- kind|touches|age|distance
    side      VARCHAR(12)  NOT NULL CHECK (side IN ('SUPPORT','RESISTANCE')),
    tests     INTEGER NOT NULL,
    holds     INTEGER NOT NULL,
    hold_rate DOUBLE PRECISION GENERATED ALWAYS AS (holds::double precision / NULLIF(tests, 0)) STORED,
    computed_at TIMESTAMP NOT NULL DEFAULT now(),
    PRIMARY KEY (version, scope, bucket, side)
);

-- The levels shown. The CHECKs make the 70% / 30-test bar impossible to bypass, even by a bug.
CREATE TABLE IF NOT EXISTS sr_levels (
    instrument          VARCHAR(80) NOT NULL REFERENCES index_registry(code),
    trade_date          DATE NOT NULL,
    side                VARCHAR(12) NOT NULL CHECK (side IN ('SUPPORT','RESISTANCE')),
    rank                SMALLINT NOT NULL,
    price               DOUBLE PRECISION NOT NULL,
    kind                VARCHAR(20) NOT NULL,
    touches             SMALLINT,
    hold_rate           DOUBLE PRECISION NOT NULL CHECK (hold_rate >= 0.70),
    tests               INTEGER NOT NULL CHECK (tests >= 30),
    scope               VARCHAR(10) NOT NULL,           -- OWN or POOL
    calibration_version VARCHAR(20) NOT NULL,
    close               DOUBLE PRECISION NOT NULL,
    atr                 DOUBLE PRECISION NOT NULL,
    published_at        TIMESTAMP NOT NULL DEFAULT now(),
    PRIMARY KEY (instrument, trade_date, side, rank)
);
CREATE INDEX IF NOT EXISTS ix_sr_levels_date ON sr_levels(trade_date);
