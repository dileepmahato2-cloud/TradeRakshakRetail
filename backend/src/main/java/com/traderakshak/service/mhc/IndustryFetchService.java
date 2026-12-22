package com.traderakshak.service.mhc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.service.NseExchangeFetchService;
import com.traderakshak.util.DateUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Fetches the NSE industry classification from NSE itself, so an admin no longer needs a file to upload.
 *
 * <p>NSE publishes each listed company's four-level classification (macro-economic sector, sector,
 * industry, basic industry) in the reply of its per-stock quote service, the same service the market-cap
 * fetch already reads, through the same handshake ({@link NseExchangeFetchService#fetchNseApiJson}).
 * There is no bulk file, so this asks one stock at a time with a pause between requests, on one
 * background thread, with progress and Stop.
 *
 * <p>Which stocks: the EQ, BE and BZ stocks of the latest stored NSE delivery file (the universe Sector
 * Strength ranks); when no delivery file is stored yet, the stocks with a daily NSE equity price on the
 * latest stored day. Rows go into {@code industry_classification} with today's IST date as effective_from,
 * so earlier versions stay, exactly as an upload would. A stock NSE gives no industry for is counted as
 * failed and never written with an invented one.
 */
@Slf4j
@Service
public class IndustryFetchService {

    static final String QUOTE_URL = "https://www.nseindia.com/api/quote-equity?symbol=";

    private final JdbcTemplate jdbc;
    private final NseExchangeFetchService nse;
    private final MarketHealthPipeline pipeline;
    private final ObjectMapper json = new ObjectMapper();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "industry-fetch");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean stopRequested = new AtomicBoolean(false);
    private volatile Map<String, Object> status = Map.of("running", false);

    @Value("${mh.nse.quote-gap-ms:400}") long gapMs;
    /** Overridable in tests so they never reach NSE. */
    String quoteUrl = QUOTE_URL;

    public IndustryFetchService(JdbcTemplate jdbc, NseExchangeFetchService nse, MarketHealthPipeline pipeline) {
        this.jdbc = jdbc;
        this.nse = nse;
        this.pipeline = pipeline;
    }

    /** One stock's classification as NSE gives it; industry is required. */
    record Row(String symbol, String isin, String company, String macro, String sector, String industry, String basic) {}

    /**
     * Reads the classification out of one quote reply. Fields are found by name under
     * {@code industryInfo} and {@code info}, so a reply without an industry gives null, never a guess.
     */
    Row parse(String symbol, String body) throws Exception {
        if (body == null || body.isBlank()) return null;
        JsonNode root = json.readTree(body);
        JsonNode ind = root.path("industryInfo");
        JsonNode info = root.path("info");
        String industry = text(ind, "industry");
        if (industry == null) return null;
        String isin = text(info, "isin");
        if (isin == null) isin = text(root.path("metadata"), "isin");
        return new Row(symbol, isin, text(info, "companyName"), text(ind, "macro"), text(ind, "sector"), industry, text(ind, "basicIndustry"));
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n == null ? null : n.get(field);
        if (v == null || v.isNull()) return null;
        String s = v.asText().trim();
        return s.isEmpty() || s.equals("-") || s.equalsIgnoreCase("NA") ? null : s;
    }

    /** The stocks to classify: the latest delivery file's EQ/BE/BZ stocks, else the latest daily NSE equity prices. */
    List<String> universe() {
        List<String> s = jdbc.queryForList("SELECT DISTINCT upper(symbol) FROM broker_delivery_volumes WHERE broker_name='nse' "
            + "AND series IN ('EQ','BE','BZ') AND trade_date=(SELECT max(trade_date) FROM broker_delivery_volumes WHERE broker_name='nse') ORDER BY 1", String.class);
        if (!s.isEmpty()) return s;
        return jdbc.queryForList("SELECT DISTINCT upper(symbol) FROM broker_market_candles WHERE exchange_segment='NSE_EQ' AND interval_key=0 "
            + "AND symbol IS NOT NULL AND trade_date=(SELECT max(trade_date) FROM broker_market_candles WHERE exchange_segment='NSE_EQ' AND interval_key=0) ORDER BY 1", String.class);
    }

    public Map<String, Object> status() { return status; }

    /**
     * Starts the fetch in the background. With onlyMissing, stocks that already have any classification
     * are skipped, so a stopped or partly failed run can simply be started again.
     */
    public synchronized Map<String, Object> start(boolean onlyMissing, long userId) {
        if (running.get()) throw new IllegalStateException("An industry fetch is already running.");
        List<String> all = universe();
        if (all.isEmpty()) throw new IllegalStateException("No traded stocks are stored yet. Fetch the NSE delivery file or daily prices first, then fetch industries.");
        Set<String> have = onlyMissing ? new HashSet<>(jdbc.queryForList("SELECT DISTINCT symbol FROM industry_classification", String.class)) : Set.of();
        List<String> todo = all.stream().filter(x -> !have.contains(x)).toList();
        LocalDate effective = LocalDate.parse(DateUtil.today());
        stopRequested.set(false);
        running.set(true);
        Map<String, Object> st = new LinkedHashMap<>();
        st.put("running", true); st.put("total", todo.size()); st.put("done", 0); st.put("saved", 0); st.put("failed", 0);
        st.put("skipped_already_classified", all.size() - todo.size()); st.put("effective_from", effective.toString());
        st.put("started_at", DateUtil.now()); st.put("current", ""); st.put("failures", List.of());
        status = Collections.unmodifiableMap(st);
        worker.submit(() -> runAll(todo, effective, userId, all.size() - todo.size()));
        return status;
    }

    public void stop() {
        if (!running.get()) throw new IllegalStateException("No industry fetch is running.");
        stopRequested.set(true);
    }

    private void runAll(List<String> todo, LocalDate effective, long userId, int skipped) {
        int done = 0, saved = 0, failed = 0;
        List<Map<String, String>> failures = new ArrayList<>();
        Set<String> industries = new TreeSet<>();
        String outcome = "COMPLETED";
        try {
            for (String sym : todo) {
                if (stopRequested.get()) { outcome = "STOPPED"; break; }
                publish(todo.size(), done, saved, failed, skipped, effective, sym, failures, true, null);
                String why;
                try {
                    Row r = parse(sym, nse.fetchNseApiJson(quoteUrl + URLEncoder.encode(sym, StandardCharsets.UTF_8)));
                    if (r == null) why = "NSE gave no industry for this stock";
                    else {
                        jdbc.update("INSERT INTO industry_classification(symbol,effective_from,isin,company_name,macro_sector,sector,industry,basic_industry,uploaded_by) "
                            + "VALUES (?,?,?,?,?,?,?,?,?) ON CONFLICT (symbol,effective_from) DO UPDATE SET isin=EXCLUDED.isin, company_name=EXCLUDED.company_name, "
                            + "macro_sector=EXCLUDED.macro_sector, sector=EXCLUDED.sector, industry=EXCLUDED.industry, basic_industry=EXCLUDED.basic_industry, uploaded_by=EXCLUDED.uploaded_by",
                            r.symbol(), effective, r.isin(), r.company(), r.macro(), r.sector(), r.industry(), r.basic(), userId);
                        industries.add(r.industry());
                        saved++;
                        why = null;
                    }
                } catch (Exception e) {
                    why = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                }
                if (why != null) {
                    failed++;
                    if (failures.size() < 50) failures.add(Map.of("symbol", sym, "reason", why));
                }
                done++;
                // A run where the first stocks are all refused is NSE refusing this host: stop rather than ask 2,000 times.
                if (saved == 0 && failed >= 25) { outcome = "FAILED"; break; }
                try { Thread.sleep(gapMs); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); outcome = "STOPPED"; break; }
            }
            jdbc.update("INSERT INTO upload_logs(user_id,file_name,data_type,source,status,total_records,imported_records,failed_records,error_message,uploaded_at,created_at) "
                + "VALUES (?,?,'INDUSTRY_CLASSIFICATION','NSE',?,?,?,?,?,now()::text,now()::text)",
                userId, "Fetched from NSE", outcome, done, saved, failed,
                failures.isEmpty() ? null : failures.get(0).get("symbol") + ": " + failures.get(0).get("reason"));
            if (saved > 0) {
                try { pipeline.runAll("industry-fetch"); } catch (Exception e) { log.warn("[IndustryFetch] Sector Strength recalculation after the fetch failed: {}", e.getMessage()); }
            }
            log.info("[IndustryFetch] {}: {} of {} asked, {} saved in {} industries, {} failed, {} already classified",
                outcome, done, todo.size(), saved, industries.size(), failed, skipped);
        } catch (Exception e) {
            outcome = "FAILED";
            log.warn("[IndustryFetch] stopped by an error: {}", e.getMessage());
        } finally {
            running.set(false);
            Map<String, Object> st = new LinkedHashMap<>(publish(todo.size(), done, saved, failed, skipped, effective, "", failures, false, outcome));
            st.put("industries", industries.size());
            status = Collections.unmodifiableMap(st);
        }
    }

    private Map<String, Object> publish(int total, int done, int saved, int failed, int skipped, LocalDate eff, String current,
                                        List<Map<String, String>> failures, boolean isRunning, String outcome) {
        Map<String, Object> st = new LinkedHashMap<>(status);
        st.put("running", isRunning); st.put("total", total); st.put("done", done); st.put("saved", saved); st.put("failed", failed);
        st.put("skipped_already_classified", skipped); st.put("effective_from", eff.toString()); st.put("current", current);
        st.put("failures", List.copyOf(failures));
        if (outcome != null) { st.put("outcome", outcome); st.put("finished_at", DateUtil.now()); }
        status = Collections.unmodifiableMap(st);
        return st;
    }
}
