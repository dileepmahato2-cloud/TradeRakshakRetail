#!/bin/bash
# ===========================================================================
#  NIFTY500-DIAGNOSTIC.sh - why does Market Health still say "0 of 500 have
#  200 sessions" after a fetch?  Collects the answer into ONE file.
#
#  Usage on the server:
#      bash NIFTY500-DIAGNOSTIC.sh
#
#  Writes:  /home/ec2-user/nifty500-diagnostic.txt  (download with FileZilla)
#
#  It only READS. No table is written, no service is restarted, nothing is
#  deleted. Safe to run while the application is up.
# ===========================================================================

OUT="${HOME}/nifty500-diagnostic.txt"
LOG="${HOME}/app.log"
DB="traderakshak"

run_sql() {
    if sudo -n -u postgres psql -d "$DB" -X -A -F'|' -c "$1" 2>/dev/null; then return 0; fi
    PGPASSWORD="${PGPASSWORD:-123456}" psql -h localhost -U postgres -d "$DB" -X -A -F'|' -c "$1" 2>&1
}

N500="SELECT DISTINCT upper(trim(symbol)) FROM stock_index_membership WHERE index_key='NIFTY_500' AND coalesce(is_active,1)=1"

{
echo "================================================================"
echo " Nifty 500 history diagnostic - $(date '+%Y-%m-%d %H:%M:%S %Z')"
echo "================================================================"

echo
echo "### 1. RUNNING BUILD ###########################################"
ps -eo pid,lstart,etime,cmd | grep -i '[t]raderakshak' || echo "NO traderakshak process running"
grep -n "Started TradeRakshakApplication" "$LOG" 2>/dev/null | tail -2

echo
echo "### 2. LAST BACKFILL JOBS (what range was actually fetched?) ###"
run_sql "SELECT id, status, mode, from_date, to_date, total_instruments AS stocks, successful_instruments AS saved, skipped_instruments AS no_data, failed_instruments AS failed, imported_candles AS candles, created_at, completed_at, left(message,120) AS message FROM dhan_historical_jobs ORDER BY id DESC LIMIT 8;"

echo
echo "### 3. NIFTY 500 MEMBERSHIP ####################################"
run_sql "SELECT count(*) AS members FROM ($N500) m;"

echo
echo "### 4. DAILY SESSIONS PER NIFTY 500 STOCK (needs 200) ##########"
run_sql "WITH c AS (SELECT upper(trim(symbol)) s, count(DISTINCT trade_date) n, min(trade_date) first_day, max(trade_date) last_day FROM broker_market_candles WHERE upper(coalesce(candle_mode,''))='DAILY' AND close>0 AND upper(trim(symbol)) IN ($N500) GROUP BY 1) SELECT count(*) FILTER (WHERE n>=200) AS with_200_plus, count(*) FILTER (WHERE n BETWEEN 100 AND 199) AS s100_199, count(*) FILTER (WHERE n BETWEEN 20 AND 99) AS s20_99, count(*) FILTER (WHERE n<20) AS under_20, min(n) AS min_sessions, max(n) AS max_sessions, min(first_day) AS earliest_day, max(last_day) AS latest_day FROM c;"

echo
echo "### 5. NIFTY 500 DAILY ROWS PER MONTH (where is the gap?) #####"
run_sql "SELECT substr(trade_date,1,7) AS month, count(DISTINCT trade_date) AS sessions, count(DISTINCT upper(trim(symbol))) AS stocks, count(*) AS rows FROM broker_market_candles WHERE upper(coalesce(candle_mode,''))='DAILY' AND close>0 AND trade_date>='2025-04-01' AND upper(trim(symbol)) IN ($N500) GROUP BY 1 ORDER BY 1;"

echo
echo "### 6. TEN SHORTEST HISTORIES #################################"
run_sql "SELECT upper(trim(symbol)) AS symbol, count(DISTINCT trade_date) AS sessions, min(trade_date) AS first_day, max(trade_date) AS last_day FROM broker_market_candles WHERE upper(coalesce(candle_mode,''))='DAILY' AND close>0 AND upper(trim(symbol)) IN ($N500) GROUP BY 1 ORDER BY 2 LIMIT 10;"

echo
echo "### 7. BACKFILL + MARKET HEALTH LOG LINES (latest 40) ##########"
grep -nE "\[Backfill\]|MarketRegime|scoped to Nifty 500|Nifty 500" "$LOG" 2>/dev/null | tail -40

echo
echo "### 8. RS BENCHMARK: NIFTY 500 OFFICIAL CLOSES (RSI 45 Volume) ###"
echo "RS needs symbol NIFTY500 on the session 55 trading days back AND on the latest session."
run_sql "SELECT symbol, count(*) AS days, min(trade_date) AS first_day, max(trade_date) AS last_day FROM index_data WHERE symbol IN ('NIFTY500','NIFTY50') GROUP BY 1 ORDER BY 1;"
run_sql "SELECT trade_date, close FROM index_data WHERE symbol='NIFTY500' ORDER BY trade_date DESC LIMIT 3;"

echo
echo "### 9. LIVE NIFTY 500 BARS (new build only, during market) #####"
run_sql "SELECT trade_date, count(*) AS bars, max(candle_time) AS last_bar FROM broker_index_candles WHERE upper(replace(symbol,' ',''))='NIFTY500' GROUP BY 1 ORDER BY 1 DESC LIMIT 3;"

echo
echo "================================================================"
echo " End. Send this file."
echo "================================================================"
} > "$OUT" 2>&1

echo "Diagnostic written to: $OUT"
echo "Download it with FileZilla and send it over."
