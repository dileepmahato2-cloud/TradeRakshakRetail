package com.traderakshak.service.mhc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.service.IndexHistoryFetchService;
import com.traderakshak.service.NseExchangeFetchService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Market Data Upload & Backfill (Prompt 4, docs/03): downloads NSE's public end-of-day files one date at a
 * time, oldest first, at most one request per {@code mh.nse.min-gap-ms}, and stores each into its master
 * table. Every file and day of a backfill is a row of mh_backfill_items, so a stopped run resumes and
 * failed days can be retried. NSE's download restrictions are respected: a refusal (403) is reported,
 * never worked around.
 *
 * <p>Datasets and where they go:
 * <ul>
 *   <li>INDEX_CLOSE: ind_close_all into index_data (the existing loader's parser and upsert);</li>
 *   <li>DELIVERY: sec_bhavdata_full into broker_delivery_volumes, broker_name 'nse';</li>
 *   <li>PARTICIPANT_OI: fao_participant_oi into participant_oi;</li>
 *   <li>FO_BHAVCOPY: only the Nifty 50 skew is kept (hs_raw_inputs.skew); the 2 GB server cannot hold
 *       the whole F&O bhavcopy history and nothing else needs it.</li>
 * </ul>
 */
@Slf4j
@Service
public class MarketDataLoader {

    public static final List<String> DATASETS = List.of("INDEX_CLOSE", "DELIVERY", "PARTICIPANT_OI", "FO_BHAVCOPY");
    static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("ddMMyyyy");
    private static final DateTimeFormatter DMON = DateTimeFormatter.ofPattern("ddMMMyyyy", Locale.ENGLISH);
    private static final DateTimeFormatter MON = DateTimeFormatter.ofPattern("MMM", Locale.ENGLISH);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final NseExchangeFetchService nse;
    private final IndexHistoryFetchService indexCloses;
    private final ObjectMapper json;
    private final MarketHealthPipeline pipeline;

    @Value("${mh.nse.archive-base-url:https://nsearchives.nseindia.com}") String base;
    @Value("${mh.nse.min-gap-ms:1200}") long minGapMs;
    @Value("${mh.nse.udiff-from:2024-07-08}") String udiffFrom;
    @Value("${mh.skew.rate:0.065}") double skewRate;
    @Value("${mh.skew.min-days-to-expiry:3}") int skewMinDays;
    @Value("${mh.daily.gap-fill-days:10}") int gapFillDays;
    @Value("${mh.daily.enabled:true}") boolean dailyEnabled;

    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "market-data-backfill"); t.setDaemon(true); return t; });
    private final AtomicBoolean stop = new AtomicBoolean();
    private volatile String runningId;
    private long lastRequest;

    public MarketDataLoader(JdbcTemplate jdbc, org.springframework.transaction.PlatformTransactionManager tm, NseExchangeFetchService nse,
                            IndexHistoryFetchService indexCloses, ObjectMapper json, MarketHealthPipeline pipeline) {
        this.jdbc = jdbc; this.tx = new TransactionTemplate(tm); this.nse = nse; this.indexCloses = indexCloses; this.json = json; this.pipeline = pipeline;
    }

    // ── File addresses ───────────────────────────────────────────────────────────────────────

    /** The archive addresses to try for one dataset and day, preferred first. */
    public List<String> urls(String dataset, LocalDate d) {
        String b = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        boolean udiff = !d.isBefore(LocalDate.parse(udiffFrom));
        String ymd = d.format(DateTimeFormatter.BASIC_ISO_DATE), dmy = d.format(DMY);
        String legacyFo = b + "/content/historical/DERIVATIVES/" + d.getYear() + "/" + d.format(MON).toUpperCase(Locale.ROOT)
            + "/fo" + d.format(DMON).toUpperCase(Locale.ROOT) + "bhav.csv.zip";
        String udiffFo = b + "/content/fo/BhavCopy_NSE_FO_0_0_0_" + ymd + "_F_0000.csv.zip";
        return switch (dataset) {
            case "INDEX_CLOSE" -> List.of(b + "/content/indices/ind_close_all_" + dmy + ".csv");
            case "DELIVERY" -> List.of(b + "/products/content/sec_bhavdata_full_" + dmy + ".csv");
            case "PARTICIPANT_OI" -> List.of(b + "/content/nsccl/fao_participant_oi_" + dmy + ".csv");
            case "FO_BHAVCOPY" -> udiff ? List.of(udiffFo, legacyFo) : List.of(legacyFo, udiffFo);
            default -> throw new IllegalArgumentException("Unknown dataset " + dataset);
        };
    }

    // ── One dataset, one day ─────────────────────────────────────────────────────────────────

    public record DayResult(String dataset, LocalDate date, String status, int rows, String message) {}

    /** NSE trading day: a weekday that is not in the stored NSE holiday list. */
    public boolean tradingDay(LocalDate d) {
        if (d.getDayOfWeek().getValue() >= 6) return false;
        Integer n = jdbc.queryForObject("SELECT count(*) FROM market_holidays WHERE exchange='NSE' AND holiday_date=?", Integer.class, d);
        return n == null || n == 0;
    }

    /** True when the day's data is stored and usable (enough rows), not merely present. */
    public boolean loaded(String dataset, LocalDate d) {
        Integer n = switch (dataset) {
            case "INDEX_CLOSE" -> jdbc.queryForObject("SELECT count(*) FROM index_data WHERE trade_date=? AND close>0", Integer.class, d.toString());
            case "DELIVERY" -> jdbc.queryForObject("SELECT count(*) FROM broker_delivery_volumes WHERE broker_name='nse' AND trade_date=? AND close_price>0", Integer.class, d.toString());
            case "PARTICIPANT_OI" -> jdbc.queryForObject("SELECT count(*) FROM participant_oi WHERE trade_date=? AND client_type='FII'", Integer.class, d);
            case "FO_BHAVCOPY" -> jdbc.queryForObject("SELECT count(*) FROM hs_raw_inputs WHERE trade_date=? AND skew IS NOT NULL", Integer.class, d);
            default -> 0;
        };
        int need = switch (dataset) { case "INDEX_CLOSE" -> 50; case "DELIVERY" -> 500; default -> 1; };
        return n != null && n >= need;
    }

    public DayResult loadDay(String dataset, LocalDate d, boolean force) {
        if (!tradingDay(d)) return new DayResult(dataset, d, "SKIPPED", 0, "Not a trading day");
        if (!force && loaded(dataset, d)) return new DayResult(dataset, d, "ALREADY", 0, "Already stored");
        List<String> errors = new ArrayList<>();
        boolean notFound = true;
        for (String url : urls(dataset, d)) {
            try {
                byte[] bytes = download(url);
                int rows = store(dataset, d, bytes);
                return rows > 0 ? new DayResult(dataset, d, "DONE", rows, rows + " row(s) saved")
                                : new DayResult(dataset, d, "NO_DATA", 0, "The file had no usable rows");
            } catch (Exception e) {
                String m = String.valueOf(e.getMessage());
                if (!m.contains("HTTP 404")) notFound = false;
                errors.add(m.length() > 200 ? m.substring(0, 200) : m);
            }
        }
        if (notFound) return new DayResult(dataset, d, "NO_FILE", 0, "NSE has no file for this day (holiday or not yet published)");
        String msg = String.join("; ", errors);
        if (msg.contains("HTTP 403")) msg = "NSE refused the download (HTTP 403). It was not retried in another way. " + msg;
        return new DayResult(dataset, d, "FAILED", 0, msg);
    }

    private synchronized byte[] download(String url) throws Exception {
        long wait = lastRequest + minGapMs - System.currentTimeMillis();
        if (wait > 0) Thread.sleep(wait);
        try { return nse.fetchArchiveBytes(url); }
        finally { lastRequest = System.currentTimeMillis(); }
    }

    int store(String dataset, LocalDate d, byte[] bytes) throws Exception {
        String text = NseFileParsers.unzipFirst(bytes);
        NseFileParsers.requireNotHtml(text);
        return switch (dataset) {
            case "INDEX_CLOSE" -> indexCloses.loadCsv(text, d);
            case "DELIVERY" -> storeDelivery(NseFileParsers.delivery(text, d), d);
            case "PARTICIPANT_OI" -> storeParticipants(NseFileParsers.participantOi(text), d);
            case "FO_BHAVCOPY" -> storeSkew(NseFileParsers.niftyOptions(text), d);
            default -> 0;
        };
    }

    /** Replaces the day in one transaction. Only main-board, trade-for-trade and Z-group series are kept. */
    public int storeDelivery(List<NseFileParsers.DeliveryRow> rows, LocalDate d) {
        Map<String, NseFileParsers.DeliveryRow> bySymbol = new LinkedHashMap<>();
        for (var r : rows) if (r.series() != null && SectorEngine.SERIES.contains(r.series())) bySymbol.putIfAbsent(r.symbol(), r);
        if (bySymbol.isEmpty()) return 0;
        String day = d.toString();
        return tx.execute(s -> {
            jdbc.update("DELETE FROM broker_delivery_volumes WHERE broker_name='nse' AND trade_date=?", day);
            List<Object[]> args = new ArrayList<>();
            for (var r : bySymbol.values())
                args.add(new Object[]{r.symbol(), day, r.tradedQty(), r.deliveryQty(), r.deliveryPct(), r.series(), r.prevClose(), r.open(),
                    r.high(), r.low(), r.close(), r.avgPrice(), r.tradedValue(), r.trades()});
            jdbc.batchUpdate("INSERT INTO broker_delivery_volumes(broker_name,exchange,symbol,trade_date,traded_quantity,delivery_quantity,"
                + "delivery_pct,series,prev_close,open_price,high_price,low_price,close_price,avg_price,traded_value,total_trades,created_at) "
                + "VALUES ('nse','NSE',?,?,?,?,?,?,?,?,?,?,?,?,?,?,now()::text)", args);
            return args.size();
        });
    }

    public int storeParticipants(List<NseFileParsers.ParticipantRow> rows, LocalDate d) {
        return tx.execute(s -> {
            jdbc.update("DELETE FROM participant_oi WHERE trade_date=?", d);
            for (var r : rows)
                jdbc.update("INSERT INTO participant_oi(trade_date,client_type,fut_index_long,fut_index_short,fut_stock_long,fut_stock_short,"
                    + "opt_index_call_long,opt_index_put_long,opt_index_call_short,opt_index_put_short,total_long,total_short) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                    d, r.clientType(), r.futIdxLong(), r.futIdxShort(), r.futStkLong(), r.futStkShort(), r.optIdxCallLong(), r.optIdxPutLong(),
                    r.optIdxCallShort(), r.optIdxPutShort(), r.totalLong(), r.totalShort());
            return rows.size();
        });
    }

    /** Spot: the file's underlying price (UDiFF), else Nifty 50's close for the day from index_data. */
    int storeSkew(List<NseFileParsers.OptionRow> rows, LocalDate d) throws Exception {
        if (rows.isEmpty()) return 0;
        Double spot = rows.stream().map(NseFileParsers.OptionRow::underlying).filter(Objects::nonNull).filter(x -> x > 0).findFirst().orElse(null);
        if (spot == null) {
            List<Double> c = jdbc.queryForList("SELECT close::float8 FROM index_data WHERE symbol='NIFTY50' AND trade_date=?", Double.class, d.toString());
            spot = c.isEmpty() ? null : c.get(0);
        }
        if (spot == null) throw new IllegalStateException("No Nifty 50 close for " + d + ": load INDEX_CLOSE first");
        NseFileParsers.Skew k = NseFileParsers.skew(rows, d, spot, skewRate, skewMinDays);
        if (k == null) return 0;
        Map<String, Object> det = new LinkedHashMap<>();
        det.put("expiry", k.expiry().toString()); det.put("spot", k.spot()); det.put("put_strike", k.putStrike());
        det.put("call_strike", k.callStrike()); det.put("put_iv", k.putIv()); det.put("call_iv", k.callIv()); det.put("rate", skewRate);
        jdbc.update("INSERT INTO hs_raw_inputs(trade_date, skew, skew_detail, updated_at) VALUES (?,?,CAST(? AS jsonb),now()) "
            + "ON CONFLICT (trade_date) DO UPDATE SET skew=EXCLUDED.skew, skew_detail=EXCLUDED.skew_detail, updated_at=now()",
            d, k.value(), json.writeValueAsString(det));
        return 1;
    }

    // ── Backfill jobs ────────────────────────────────────────────────────────────────────────

    /** Creates a run with one item per dataset and weekday, and starts it. */
    public synchronized String startBackfill(LocalDate from, LocalDate to, List<String> datasets, boolean force, Long userId) {
        if (runningId != null) throw new IllegalStateException("A backfill is already running (" + runningId + "). Stop it first.");
        if (to.isBefore(from)) { LocalDate t = from; from = to; to = t; }
        LocalDate today = LocalDate.now(IST);
        if (to.isAfter(today)) to = today;
        if (from.isBefore(today.minusYears(10).minusDays(1))) throw new IllegalArgumentException("A backfill covers at most 10 years");
        List<String> ds = datasets == null || datasets.isEmpty() ? DATASETS : datasets.stream().filter(DATASETS::contains).toList();
        if (ds.isEmpty()) throw new IllegalArgumentException("No known dataset chosen");
        String id = "BF-" + DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(LocalDateTime.now(IST));
        Map<String, Object> det = new LinkedHashMap<>();
        det.put("from", from.toString()); det.put("to", to.toString()); det.put("datasets", ds); det.put("force", force);
        try {
            jdbc.update("INSERT INTO mh_job_runs(run_id,job,scope,state,detail,started_by) VALUES (?,?,?,?,CAST(? AS jsonb),?)",
                id, "BACKFILL", String.join(",", ds), "QUEUED", json.writeValueAsString(det), userId);
        } catch (Exception e) { throw new IllegalStateException(e); }
        List<Object[]> items = new ArrayList<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1))
            if (d.getDayOfWeek().getValue() <= 5) for (String s : ds) items.add(new Object[]{id, s, d});
        jdbc.batchUpdate("INSERT INTO mh_backfill_items(run_id,dataset,trade_date) VALUES (?,?,?)", items);
        launch(id, force);
        return id;
    }

    /** Continues a stopped run, or re-tries only its failed days. */
    public synchronized void resume(String id, boolean failedOnly) {
        if (runningId != null) throw new IllegalStateException("A backfill is already running (" + runningId + ")");
        if (failedOnly) jdbc.update("UPDATE mh_backfill_items SET status='PENDING', message=NULL WHERE run_id=? AND status='FAILED'", id);
        Boolean force = jdbc.queryForObject("SELECT coalesce((detail->>'force')::boolean,false) FROM mh_job_runs WHERE run_id=?", Boolean.class, id);
        launch(id, Boolean.TRUE.equals(force));
    }

    public void stop() { stop.set(true); }

    private void launch(String id, boolean force) {
        runningId = id;
        stop.set(false);
        jdbc.update("UPDATE mh_job_runs SET state='RUNNING', finished_at=NULL WHERE run_id=?", id);
        worker.submit(() -> run(id, force));
    }

    void run(String id, boolean force) {
        String state = "DONE";
        try {
            while (!stop.get()) {
                List<Map<String, Object>> next = jdbc.queryForList("SELECT dataset, trade_date FROM mh_backfill_items WHERE run_id=? AND status='PENDING' "
                    + "ORDER BY trade_date, array_position(ARRAY['INDEX_CLOSE','DELIVERY','PARTICIPANT_OI','FO_BHAVCOPY']::varchar[], dataset::varchar) LIMIT 1", id);
                if (next.isEmpty()) break;
                String ds = (String) next.get(0).get("dataset");
                LocalDate d = ((java.sql.Date) next.get(0).get("trade_date")).toLocalDate();
                DayResult r;
                try { r = loadDay(ds, d, force); }
                catch (Exception e) { r = new DayResult(ds, d, "FAILED", 0, String.valueOf(e.getMessage())); }
                jdbc.update("UPDATE mh_backfill_items SET status=?, rows_saved=?, message=?, updated_at=now() WHERE run_id=? AND dataset=? AND trade_date=?",
                    r.status(), r.rows(), r.message(), id, ds, d);
            }
            if (stop.get()) state = "STOPPED";
            else {
                Integer failed = jdbc.queryForObject("SELECT count(*) FROM mh_backfill_items WHERE run_id=? AND status='FAILED'", Integer.class, id);
                state = failed != null && failed > 0 ? "DONE_WITH_FAILURES" : "DONE";
            }
        } catch (Exception e) {
            state = "FAILED";
            log.warn("Backfill {} stopped by an error: {}", id, e.getMessage());
            jdbc.update("UPDATE mh_job_runs SET error=? WHERE run_id=?", String.valueOf(e.getMessage()), id);
        } finally {
            jdbc.update("UPDATE mh_job_runs SET state=?, finished_at=now() WHERE run_id=?", state, id);
            runningId = null;
        }
        if (!"STOPPED".equals(state) && !"FAILED".equals(state)) {
            try { pipeline.runAll("backfill " + id); } catch (Exception e) { log.warn("Recalculation after backfill {} failed: {}", id, e.getMessage()); }
        }
    }

    public String runningId() { return runningId; }

    public Map<String, Object> status(String id) {
        Map<String, Object> out = new LinkedHashMap<>(jdbc.queryForMap("SELECT run_id, job, scope, state, error, detail::text AS detail, to_char(started_at::timestamptz AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM-DD HH24:MI:SS') AS started_at, to_char(finished_at::timestamptz AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM-DD HH24:MI:SS') AS finished_at FROM mh_job_runs WHERE run_id=?", id));
        out.put("counts", jdbc.queryForList("SELECT dataset, status, count(*) AS days, sum(rows_saved) AS rows FROM mh_backfill_items WHERE run_id=? GROUP BY 1,2 ORDER BY 1,2", id));
        out.put("failures", jdbc.queryForList("SELECT dataset, trade_date::text AS trade_date, message FROM mh_backfill_items WHERE run_id=? AND status='FAILED' ORDER BY trade_date LIMIT 50", id));
        Integer total = jdbc.queryForObject("SELECT count(*) FROM mh_backfill_items WHERE run_id=?", Integer.class, id);
        Integer done = jdbc.queryForObject("SELECT count(*) FROM mh_backfill_items WHERE run_id=? AND status<>'PENDING'", Integer.class, id);
        out.put("total", total); out.put("done", done);
        out.put("running", id.equals(runningId));
        return out;
    }

    public List<Map<String, Object>> runs() {
        return jdbc.queryForList("SELECT run_id, job, scope, state, to_char(started_at::timestamptz AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM-DD HH24:MI:SS') AS started_at, to_char(finished_at::timestamptz AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM-DD HH24:MI:SS') AS finished_at FROM mh_job_runs ORDER BY mh_job_runs.started_at DESC LIMIT 20");
    }

    /** What is stored per dataset: first and last day, number of days. */
    public List<Map<String, Object>> coverage() {
        List<Map<String, Object>> out = new ArrayList<>();
        out.add(row("INDEX_CLOSE", "Index closes (all NSE indices)", "SELECT min(trade_date), max(trade_date), count(DISTINCT trade_date) FROM index_data WHERE close>0"));
        out.add(row("DELIVERY", "NSE delivery file (stocks, ETFs incl. GOLDBEES)", "SELECT min(trade_date), max(trade_date), count(DISTINCT trade_date) FROM broker_delivery_volumes WHERE broker_name='nse' AND close_price>0"));
        out.add(row("PARTICIPANT_OI", "Participant-wise open interest (FII)", "SELECT min(trade_date)::text, max(trade_date)::text, count(DISTINCT trade_date) FROM participant_oi"));
        out.add(row("FO_BHAVCOPY", "F&O bhavcopy (Nifty 50 skew)", "SELECT min(trade_date)::text, max(trade_date)::text, count(*) FROM hs_raw_inputs WHERE skew IS NOT NULL"));
        Integer members = jdbc.queryForObject("SELECT count(*) FROM stock_index_membership WHERE index_key='NIFTY_500' AND is_active=1", Integer.class);
        Integer classified = jdbc.queryForObject("SELECT count(DISTINCT symbol) FROM industry_classification", Integer.class);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("dataset", "REFERENCE"); m.put("nifty500_members", members); m.put("classified_symbols", classified);
        out.add(m);
        return out;
    }

    private Map<String, Object> row(String ds, String label, String sql) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("dataset", ds); m.put("label", label);
        jdbc.query(sql, rs -> { m.put("first", rs.getString(1)); m.put("last", rs.getString(2)); m.put("days", rs.getInt(3)); });
        return m;
    }

    // ── Daily run ────────────────────────────────────────────────────────────────────────────

    /**
     * 20:50 IST on weekdays, then every 15 minutes until 23:30 while any of today's files is missing:
     * loads today and fills gaps of the last {@code gapFillDays} trading days, then recalculates.
     */
    @Scheduled(cron = "${mh.daily.cron:0 50,5,20,35 20-23 * * MON-FRI}", zone = "Asia/Kolkata")
    public void daily() {
        if (!dailyEnabled || runningId != null) return;
        LocalTime now = LocalTime.now(IST);
        if (now.isBefore(LocalTime.of(20, 50)) || now.isAfter(LocalTime.of(23, 30))) return;
        LocalDate today = LocalDate.now(IST);
        if (!tradingDay(today)) return;
        if (DATASETS.stream().allMatch(ds -> loaded(ds, today)) && Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM mh_job_runs WHERE job='DAILY' AND trade_date=? AND state='DONE')", Boolean.class, today))) return;
        String id = "DAILY-" + DateTimeFormatter.ofPattern("yyyyMMdd-HHmm").format(LocalDateTime.now(IST));
        jdbc.update("INSERT INTO mh_job_runs(run_id,job,trade_date,state) VALUES (?,?,?,?)", id, "DAILY", today, "FETCHING");
        List<String> missing = new ArrayList<>();
        int days = 0;
        for (LocalDate d = today; days < gapFillDays; d = d.minusDays(1)) {
            if (!tradingDay(d)) continue;
            days++;
            for (String ds : DATASETS) {
                DayResult r = loadDay(ds, d, false);
                if (d.equals(today) && !(r.status().equals("DONE") || r.status().equals("ALREADY"))) missing.add(ds + ": " + r.message());
            }
        }
        String state = missing.isEmpty() ? "DONE" : LocalTime.now(IST).isAfter(LocalTime.of(23, 15)) ? "PROVISIONAL" : "WAITING";
        jdbc.update("UPDATE mh_job_runs SET state=?, missing=?, finished_at=now() WHERE run_id=?", state, String.join("\n", missing), id);
        try { pipeline.runAll("daily " + id); } catch (Exception e) { log.warn("Daily recalculation failed: {}", e.getMessage()); }
    }
}
