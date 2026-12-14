-- Eligible stock names stored from an option or future contract (2026-12-10).
--
-- The Eligible qualification looked a stock's name up over EVERY instrument of its underlying and
-- took MIN(display_name), so an option contract won whenever it sorted first:
-- "PIDILITIND 23 FEB 1040 CALL" sorts before "Pidilite Industries". That contract name was shown
-- in the Stock Name column and stored in eligible_stock_qualification.stock_name.
--
-- Only rows whose stored name is a derivative contract of that same symbol are touched: the name
-- starts with the symbol and ends like a contract (CALL / PUT / FUT) or carries a day-month-strike
-- part. They get the NSE equity name from the instrument master (BSE when NSE has none). A row
-- with no equity name available is left as it is.
UPDATE eligible_stock_qualification e
   SET stock_name = eq.display_name
  FROM (SELECT DISTINCT ON (UPPER(TRIM(underlying_symbol)))
               UPPER(TRIM(underlying_symbol)) AS sym, TRIM(display_name) AS display_name
          FROM dhan_instruments
         WHERE UPPER(COALESCE(exchange_segment, '')) IN ('NSE_EQ', 'BSE_EQ')
           AND UPPER(COALESCE(instrument, '')) = 'EQUITY'
           AND COALESCE(TRIM(display_name), '') <> ''
         ORDER BY UPPER(TRIM(underlying_symbol)),
                  CASE WHEN UPPER(exchange_segment) = 'NSE_EQ' THEN 0 ELSE 1 END) eq
 WHERE eq.sym = UPPER(TRIM(e.symbol))
   AND UPPER(e.stock_name) LIKE UPPER(TRIM(e.symbol)) || ' %'
   AND (UPPER(e.stock_name) ~ ' (CALL|PUT|CE|PE|FUT)$'
        OR UPPER(e.stock_name) ~ ' [0-9]{1,2} [A-Z]{3} [0-9]');
