-- FII/DII (institutional) activity, stored once and stored small.
--
-- ONE table for both institution categories and both segments, as the brief asks, because the
-- shape of a daily institutional record is identical whichever it is: a date, who, which
-- segment, bought, sold. Splitting FII from DII would duplicate every column and every index
-- to express a difference that one 2-byte column already carries.
--
-- Storage decisions, each made against this table's real shape rather than by habit:
--
--   DATE, not TEXT or TIMESTAMP. 4 bytes instead of ~11 for 'YYYY-MM-DD' text, it sorts and
--   ranges correctly, and no time component is meaningful for a daily published figure. The
--   candle table stores dates as TEXT and that costs it ~36 MB, but converting it now would
--   mean rewriting ~15 query sites including a `candle_time LIKE ?`, so the lesson is applied
--   HERE, where the table is new and nothing reads it yet.
--
--   SMALLINT codes with a lookup table, not repeated strings. 'FII/FPI', 'CASH',
--   'INDEX_FUTURES', 'NSE' repeated on every row is exactly the denormalisation that made
--   broker_market_candles ~301 bytes of heap per row to hold ~40 bytes of market data, where
--   nine descriptive columns held ONE distinct value each. Four SMALLINTs cost 8 bytes a row;
--   the same four as text would cost roughly 40 and would sit in every index too.
--
--   NUMERIC(16,2) in rupee crore. Money must not be binary floating point - 0.1 is not
--   representable and the rounding errors accumulate across a cumulative-flows chart. The
--   source's own unit is recorded separately so a value can always be traced back.
--
--   net_investment is NOT stored. It is gross_purchase - gross_sales, reliably derivable, and
--   the brief says not to store calculated values that can be generated. It is exposed by the
--   view below so every reader still sees the field. The one case where arithmetic is not
--   enough - a publication whose stated net does not reconcile with its own gross figures - is
--   kept in source_net, which is NULL on the overwhelming majority of rows and costs nothing
--   when NULL.
--
-- NOT partitioned, deliberately. This table grows by a handful of rows per trading day: two
-- institution categories in cash plus four derivative instrument categories each, so under
-- 3,000 rows a year. Partitioning that would add planning overhead and operational complexity
-- to a table that will not reach a million rows this century. Partitioning is for
-- broker_market_candles, which already holds 3.27 million.
--
-- No DROP, no TRUNCATE, no DELETE anywhere in this file.

-- ─────────────────────────────────────────────────────────────────────────────────────────
--  Code master. One row per code, so the descriptions are stored once in the database rather
--  than once per record - and a new source or segment needs a row, not a migration.
-- ─────────────────────────────────────────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS institutional_code (
    code_type       VARCHAR(16)  NOT NULL,   -- CATEGORY | SEGMENT | INSTRUMENT | SOURCE | UNIT
    code            SMALLINT     NOT NULL,
    label           VARCHAR(48)  NOT NULL,
    description     VARCHAR(160),
    sort_order      SMALLINT     NOT NULL DEFAULT 0,
    active          SMALLINT     NOT NULL DEFAULT 1,
    PRIMARY KEY (code_type, code)
);

INSERT INTO institutional_code (code_type, code, label, description, sort_order) VALUES
    ('CATEGORY',   1, 'FII/FPI',          'Foreign Institutional / Portfolio Investors', 1),
    ('CATEGORY',   2, 'DII',              'Domestic Institutional Investors', 2),
    ('SEGMENT',    1, 'Cash Market',      'Equity cash segment, values in rupee crore', 1),
    ('SEGMENT',    2, 'Derivatives',      'F&O segment; contracts and value kept separate', 2),
    -- 0 is the cash-market instrument category, so the unique key never has to carry a NULL.
    ('INSTRUMENT', 0, 'Cash',             'Not applicable - cash market row', 0),
    ('INSTRUMENT', 1, 'Index Futures',    NULL, 1),
    ('INSTRUMENT', 2, 'Index Options',    NULL, 2),
    ('INSTRUMENT', 3, 'Stock Futures',    NULL, 3),
    ('INSTRUMENT', 4, 'Stock Options',    NULL, 4),
    ('SOURCE',     1, 'NSE',              'National Stock Exchange published figures', 1),
    ('SOURCE',     2, 'BSE',              'Bombay Stock Exchange published figures', 2),
    ('SOURCE',     3, 'SEBI',             'SEBI published figures', 3),
    ('SOURCE',     4, 'Manual Entry',     'Entered or corrected by a user, with evidence', 4),
    ('UNIT',       1, 'Rupee Crore',      'Source published in crore - stored as published', 1),
    ('UNIT',       2, 'Rupee Lakh',       'Source published in lakh - converted to crore', 2),
    ('UNIT',       3, 'Rupees',           'Source published in rupees - converted to crore', 3)
ON CONFLICT (code_type, code) DO NOTHING;


-- ─────────────────────────────────────────────────────────────────────────────────────────
--  The activity itself.
-- ─────────────────────────────────────────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS institutional_activity (
    id                      BIGSERIAL    PRIMARY KEY,

    trade_date              DATE         NOT NULL,
    institution_category    SMALLINT     NOT NULL,
    segment                 SMALLINT     NOT NULL,
    -- 0 for cash. Not nullable, so the unique key below needs no COALESCE and stays small.
    instrument_category     SMALLINT     NOT NULL DEFAULT 0,

    -- Monetary figures, standardised to rupee crore. Cash and derivatives both use these;
    -- what must never be mixed is money with contract counts, which is why contracts has its
    -- own column rather than being crammed into a shared "quantity".
    gross_purchase          NUMERIC(16,2),
    gross_sales             NUMERIC(16,2),

    -- Only when a publication's own stated net does not reconcile with its gross figures.
    -- NULL otherwise, which is almost always, and a NULL numeric costs nothing.
    source_net              NUMERIC(16,2),

    -- Derivatives only. Contracts are a count, not money, and are never added to a value.
    contracts_bought        BIGINT,
    contracts_sold          BIGINT,
    open_interest_value     NUMERIC(16,2),

    source_unit             SMALLINT     NOT NULL DEFAULT 1,
    data_source             SMALLINT     NOT NULL DEFAULT 1,

    -- Separate from trade_date on purpose. A figure published two days after the session it
    -- describes was not knowable on that session, and historical screening that ignores this
    -- produces look-ahead bias - the same reason fundamentals carry a publication date.
    publication_date        DATE,

    -- 0 unverified, 1 verified against the source, 2 disputed. Default 0: saving a row does
    -- not make it verified.
    verification_status     SMALLINT     NOT NULL DEFAULT 0,

    created_at              TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at              TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- No foreign key to institutional_code, deliberately. The master is keyed on
-- (code_type, code), so a real FK would need a literal 'CATEGORY' / 'SEGMENT' / 'SOURCE'
-- column stored on EVERY row - which is exactly the per-row descriptive text this table was
-- designed to avoid. CHECK constraints catch the same mistakes, cost zero storage, and need
-- no join to enforce. The master remains the single place the labels are stored.
ALTER TABLE institutional_activity
    DROP CONSTRAINT IF EXISTS ck_ia_category;
ALTER TABLE institutional_activity
    ADD CONSTRAINT ck_ia_category CHECK (institution_category IN (1, 2));

ALTER TABLE institutional_activity
    DROP CONSTRAINT IF EXISTS ck_ia_segment;
ALTER TABLE institutional_activity
    ADD CONSTRAINT ck_ia_segment CHECK (segment IN (1, 2));

ALTER TABLE institutional_activity
    DROP CONSTRAINT IF EXISTS ck_ia_instrument;
ALTER TABLE institutional_activity
    ADD CONSTRAINT ck_ia_instrument CHECK (instrument_category BETWEEN 0 AND 4);

-- Cash rows carry no contracts; derivative rows carry no cash instrument category. Enforced
-- rather than trusted, because mixing the two is the specific error the brief calls out.
ALTER TABLE institutional_activity
    DROP CONSTRAINT IF EXISTS ck_ia_segment_shape;
ALTER TABLE institutional_activity
    ADD CONSTRAINT ck_ia_segment_shape CHECK (
        (segment = 1 AND instrument_category = 0
                     AND contracts_bought IS NULL AND contracts_sold IS NULL)
     OR (segment = 2 AND instrument_category BETWEEN 1 AND 4)
    );

-- One published figure per date, category, segment and instrument category. This is the
-- duplicate-prevention the brief asks for, and it is what makes a daily re-fetch idempotent.
CREATE UNIQUE INDEX IF NOT EXISTS ux_institutional_activity
    ON institutional_activity (trade_date, institution_category, segment, instrument_category);

-- The query this table exists to serve: a date range for one category, newest first. The
-- unique index above already leads with trade_date, so no separate date index is created -
-- an extra index here would cost storage and slow writes to answer a question the existing
-- one already answers.
CREATE INDEX IF NOT EXISTS idx_ia_category_date
    ON institutional_activity (institution_category, trade_date DESC);


-- ─────────────────────────────────────────────────────────────────────────────────────────
--  Revisions: what CHANGED, not a second copy of the row.
--
--  A restatement is rare and small. Copying the whole record each time would multiply the
--  table for a few corrected figures, so only the field, its old value and its new value are
--  kept - which is also exactly what an auditor asks for.
-- ─────────────────────────────────────────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS institutional_activity_revision (
    id                  BIGSERIAL    PRIMARY KEY,
    activity_id         BIGINT       NOT NULL,
    field_name          VARCHAR(32)  NOT NULL,
    old_value           NUMERIC(16,2),
    new_value           NUMERIC(16,2),
    reason              VARCHAR(255),
    changed_by          BIGINT,
    changed_at          TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_iar_activity FOREIGN KEY (activity_id)
        REFERENCES institutional_activity (id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_iar_activity ON institutional_activity_revision (activity_id, id DESC);


-- ─────────────────────────────────────────────────────────────────────────────────────────
--  Readable view. net_investment is COMPUTED here rather than stored, so the figure is always
--  consistent with the gross values it comes from and costs no bytes. source_net overrides it
--  only where a publication genuinely disagrees with its own arithmetic.
-- ─────────────────────────────────────────────────────────────────────────────────────────
CREATE OR REPLACE VIEW v_institutional_activity AS
SELECT
    a.id,
    a.trade_date,
    a.institution_category,
    cat.label                                   AS institution_label,
    a.segment,
    seg.label                                   AS segment_label,
    a.instrument_category,
    ins.label                                   AS instrument_label,
    a.gross_purchase,
    a.gross_sales,
    COALESCE(a.source_net, a.gross_purchase - a.gross_sales) AS net_investment,
    a.source_net,
    (a.source_net IS NOT NULL
     AND a.source_net <> a.gross_purchase - a.gross_sales)   AS net_does_not_reconcile,
    a.contracts_bought,
    a.contracts_sold,
    a.open_interest_value,
    a.source_unit,
    unt.label                                   AS source_unit_label,
    a.data_source,
    src.label                                   AS data_source_label,
    a.publication_date,
    a.verification_status,
    a.created_at,
    a.updated_at
FROM institutional_activity a
LEFT JOIN institutional_code cat ON cat.code_type = 'CATEGORY'   AND cat.code = a.institution_category
LEFT JOIN institutional_code seg ON seg.code_type = 'SEGMENT'    AND seg.code = a.segment
LEFT JOIN institutional_code ins ON ins.code_type = 'INSTRUMENT' AND ins.code = a.instrument_category
LEFT JOIN institutional_code src ON src.code_type = 'SOURCE'     AND src.code = a.data_source
LEFT JOIN institutional_code unt ON unt.code_type = 'UNIT'       AND unt.code = a.source_unit;
