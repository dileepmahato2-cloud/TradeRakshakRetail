#!/bin/bash
# ===========================================================================
#  SERVER-DIAGNOSTIC.sh - collect everything needed to diagnose the RSI 45
#  sections showing no stocks, into ONE file you can download and send.
#
#  Usage on the server:
#      bash SERVER-DIAGNOSTIC.sh
#
#  Writes:  /home/ec2-user/diagnostic.txt
#  Then download that file with FileZilla.
#
#  It only READS. No table is written, no service is restarted, nothing is
#  deleted. Safe to run while the application is up and while the market is open.
# ===========================================================================

OUT="${HOME}/diagnostic.txt"
LOG="${HOME}/app.log"
JAR="${HOME}/traderakshak.jar"
DB="traderakshak"

# psql as whichever identity actually works on this box, without prompting.
run_sql() {
    if sudo -n -u postgres psql -d "$DB" -X -A -F'|' -c "$1" 2>/dev/null; then return 0; fi
    PGPASSWORD="${PGPASSWORD:-123456}" psql -h localhost -U postgres -d "$DB" -X -A -F'|' -c "$1" 2>&1
}

{
echo "================================================================"
echo " TradeRakshak server diagnostic"
echo " Collected: $(date '+%Y-%m-%d %H:%M:%S %Z')"
echo "================================================================"

echo
echo "### 1. IS THE NEW BUILD ACTUALLY RUNNING? #######################"
echo "--- jar file on disk ---"
ls -l --time-style=+'%Y-%m-%d %H:%M:%S' "$JAR" 2>/dev/null || echo "jar not found at $JAR"
echo "--- running java process (START TIME is what matters) ---"
ps -eo pid,lstart,etime,cmd | grep -i '[t]raderakshak' || echo "NO traderakshak process running"
echo "--- the most recent startup recorded in the log ---"
grep -n "Starting TradeRakshakApplication" "$LOG" 2>/dev/null | tail -3
echo "--- last line of the log, and its timestamp ---"
tail -1 "$LOG" 2>/dev/null
echo
echo "If the process START TIME is OLDER than the jar's timestamp, the new jar"
echo "is on disk but NOT running - the service needs restarting."

echo
echo "### 2. THE 27-NOV VOLUME GAP ####################################"
echo "--- daily candles on 2026-11-27: priced vs missing volume ---"
run_sql "SELECT count(*) AS priced, count(*) FILTER (WHERE volume IS NULL OR volume<=0) AS no_volume FROM broker_market_candles WHERE upper(coalesce(candle_mode,''))='DAILY' AND trade_date='2026-11-27' AND close>0;"
echo "--- any recent session with prices but no volume ---"
run_sql "SELECT trade_date, count(*) AS priced, count(*) FILTER (WHERE volume IS NULL OR volume<=0) AS no_volume FROM broker_market_candles WHERE upper(coalesce(candle_mode,''))='DAILY' AND close>0 AND trade_date>='2026-11-01' GROUP BY trade_date HAVING count(*) FILTER (WHERE volume IS NULL OR volume<=0)>0 ORDER BY trade_date DESC;"

echo
echo "### 3. THE EXACT STOCKS THE SCREEN CALLS PENDING ################"
echo "--- uploaded stocks that CROSSED on 27-Nov but have no volume ---"
run_sql "WITH u AS (SELECT DISTINCT ON (symbol) symbol, base_price FROM stock_upload_history WHERE entry_date <= DATE '2026-11-27' AND base_price>0 ORDER BY symbol, entry_date DESC, uploaded_at DESC, id DESC), b AS (SELECT upper(coalesce(symbol,'')) s, close, volume, ROW_NUMBER() OVER (PARTITION BY upper(coalesce(symbol,'')) ORDER BY trade_date DESC) rn FROM broker_market_candles WHERE upper(coalesce(candle_mode,''))='DAILY' AND close>0 AND trade_date<='2026-11-27') SELECT u.symbol, u.base_price, p.close AS prev_close, t.close AS current_price, coalesce(t.volume,0) AS volume FROM u JOIN (SELECT * FROM b WHERE rn=1) t ON t.s=upper(u.symbol) JOIN (SELECT * FROM b WHERE rn=2) p ON p.s=upper(u.symbol) WHERE p.close < u.base_price AND t.close >= u.base_price AND (t.volume IS NULL OR t.volume<=0) ORDER BY u.symbol;"

echo
echo "### 4. WHAT WOULD QUALIFY RIGHT NOW (conditions 1-3) ############"
echo "--- crossed AND volume above the 20-session average ---"
run_sql "WITH u AS (SELECT DISTINCT ON (symbol) symbol, base_price FROM stock_upload_history WHERE entry_date <= DATE '2026-11-27' AND base_price>0 ORDER BY symbol, entry_date DESC, uploaded_at DESC, id DESC), b AS (SELECT upper(coalesce(symbol,'')) s, close, volume, ROW_NUMBER() OVER (PARTITION BY upper(coalesce(symbol,'')) ORDER BY trade_date DESC) rn FROM broker_market_candles WHERE upper(coalesce(candle_mode,''))='DAILY' AND close>0 AND trade_date<='2026-11-27'), t AS (SELECT * FROM b WHERE rn=1), p AS (SELECT * FROM b WHERE rn=2), a AS (SELECT s, avg(volume) av FROM b WHERE rn BETWEEN 2 AND 21 GROUP BY s) SELECT u.symbol, u.base_price, p.close AS prev_close, t.close AS cur, round((t.volume/NULLIF(a.av,0))::numeric,2) AS vol_ratio FROM u JOIN t ON t.s=upper(u.symbol) JOIN p ON p.s=upper(u.symbol) JOIN a ON a.s=upper(u.symbol) WHERE p.close < u.base_price AND t.close >= u.base_price AND t.volume > a.av ORDER BY vol_ratio DESC;"

echo
echo "### 5. BACKFILL JOBS ############################################"
run_sql "SELECT id, status, mode, from_date, to_date, total_instruments, processed_instruments, successful_instruments, failed_instruments, skipped_instruments, imported_candles, left(coalesce(message,''),90) AS message FROM dhan_historical_jobs ORDER BY id DESC LIMIT 6;"
echo "--- anything stuck live would REFUSE every new start ---"
run_sql "SELECT count(*) AS stuck_jobs FROM dhan_historical_jobs WHERE status IN ('queued','running','stopping');"

echo
echo "### 6. SCHEMA AND SETTINGS ######################################"
run_sql "SELECT max(installed_rank) AS schema_version FROM flyway_schema_history;"
# The settings live in application_settings, not app_config - there is no such
# table, so this query returned an error that 2>/dev/null swallowed and the
# section printed nothing at all. is_active is shown because a row that is not
# active is never loaded into AppConfigService's cache, which makes a correct
# stored value look ignored.
run_sql "SELECT setting_key, setting_value, default_value, is_active FROM application_settings WHERE setting_key IN ('volbreakout.finalize.time','sync.enabled','stock_upload.rsi_cross_level','stock_upload.eligible_min_return','stock_upload.eligible_max_return') ORDER BY setting_key;"

echo
echo "### 7. PERFORMANCE: STATISTICS AND BLOAT ########################"
echo "--- both 'never' means the planner is working blind; VACUUM ANALYZE fixes it ---"
run_sql "SELECT relname, coalesce(last_analyze::text,'never') AS last_analyze, coalesce(last_autoanalyze::text,'never') AS last_autoanalyze, coalesce(last_vacuum::text,'never') AS last_vacuum, n_live_tup, n_dead_tup FROM pg_stat_user_tables WHERE relname IN ('broker_market_candles','tracked_stocks','stock_master','stock_upload_history') ORDER BY relname;"

echo
echo "### 8. RECENT ERRORS IN THE APPLICATION LOG #####################"
grep -nE "ERROR|WARN" "$LOG" 2>/dev/null | grep -vE "^\s*[0-9]+:\s*at |InitializeUserDetails" | tail -40

echo
echo "### 9. SECTION TIMINGS (how slow the screens are) ###############"
grep -nE "RankTiming|TrendWindow" "$LOG" 2>/dev/null | tail -10

echo
echo "================================================================"
echo " End of diagnostic. Send this file."
echo "================================================================"
} > "$OUT" 2>&1

echo "Diagnostic written to: $OUT"
echo "Size: $(wc -c < "$OUT") bytes"
echo
echo "Download it with FileZilla and send it over."
