package com.traderakshak.service.mhc;

import com.traderakshak.service.NseExchangeFetchService;
import com.traderakshak.util.DateUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Fetches stock industries from NSE's public Nifty Total Market list, one ordinary CSV file
 * ({@code Company Name, Industry, Symbol, Series, ISIN Code}) of about 750 companies, from the same
 * public archive the index-membership lists come from.
 *
 * <p>It replaced asking NSE's quote service stock by stock: NSE answers servers there with HTTP 403.
 * The list covers the larger companies and NSE's broad industry groups (22 in December 2026). Smaller
 * stocks stay without an industry, are counted in the result, and never get an invented one; a fuller
 * file can still be uploaded by hand.
 *
 * <p>The rows apply from the date the admin chooses, as an upload's do: Sector Strength ranks a day only
 * with an industry in force on that day.
 */
@Slf4j
@Service
public class IndustryFetchService {

    static final String LIST_URL = "https://nsearchives.nseindia.com/content/indices/ind_niftytotalmarket_list.csv";

    private final JdbcTemplate jdbc;
    private final NseExchangeFetchService nse;
    private final MarketHealthPipeline pipeline;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "industry-fetch");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile Map<String, Object> status = Map.of("running", false);

    /** Overridable in tests so they never reach NSE. */
    String listUrl = LIST_URL;

    public IndustryFetchService(JdbcTemplate jdbc, NseExchangeFetchService nse, MarketHealthPipeline pipeline) {
        this.jdbc = jdbc;
        this.nse = nse;
        this.pipeline = pipeline;
    }

    record Row(String symbol, String isin, String company, String industry) {}

    /** Reads the list by its column names. NSE's DUMMY placeholders and rows without an industry are left out. */
    static List<Row> parse(String csv) {
        if (csv == null || csv.isBlank()) throw new IllegalArgumentException("NSE sent an empty file");
        String text = csv.replace("\uFEFF", "");
        NseFileParsers.requireNotHtml(text);
        String[] lines = text.split("\r?\n");
        Map<String, Integer> h = NseFileParsers.header(NseFileParsers.split(lines[0]));
        Integer cSym = h.get("SYMBOL"), cInd = h.get("INDUSTRY");
        if (cSym == null || cInd == null) throw new IllegalArgumentException("NSE's list no longer has the columns Symbol and Industry");
        Map<String, Row> rows = new LinkedHashMap<>();
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].isBlank()) continue;
            List<String> f = NseFileParsers.split(lines[i]);
            String sym = NseFileParsers.text(f, cSym), ind = NseFileParsers.text(f, cInd);
            if (sym == null || ind == null || sym.toUpperCase(Locale.ROOT).startsWith("DUMMY")) continue;
            sym = sym.toUpperCase(Locale.ROOT);
            rows.putIfAbsent(sym, new Row(sym, h.get("ISINCODE") == null ? null : NseFileParsers.text(f, h.get("ISINCODE")),
                h.get("COMPANYNAME") == null ? null : NseFileParsers.text(f, h.get("COMPANYNAME")), ind));
        }
        if (rows.isEmpty()) throw new IllegalArgumentException("NSE's list has no row with both a Symbol and an Industry");
        return List.copyOf(rows.values());
    }

    public Map<String, Object> status() { return status; }

    /**
     * Starts the fetch in the background (the recalculation after it can take a while). With onlyMissing,
     * stocks that already have an industry, from an upload for example, keep it.
     */
    public synchronized Map<String, Object> start(boolean onlyMissing, LocalDate effectiveFrom, long userId) {
        if (running.get()) throw new IllegalStateException("An industry fetch is already running.");
        LocalDate today = LocalDate.parse(DateUtil.today());
        LocalDate effective = effectiveFrom == null ? today : effectiveFrom;
        if (effective.isAfter(today)) throw new IllegalStateException("Effective from cannot be in the future.");
        running.set(true);
        Map<String, Object> st = new LinkedHashMap<>();
        st.put("running", true); st.put("step", "DOWNLOADING"); st.put("effective_from", effective.toString()); st.put("started_at", DateUtil.now());
        status = Collections.unmodifiableMap(st);
        worker.submit(() -> run(onlyMissing, effective, userId));
        return status;
    }

    void run(boolean onlyMissing, LocalDate effective, long userId) {
        Map<String, Object> st = new LinkedHashMap<>(status);
        int total = 0, saved = 0;
        try {
            List<Row> rows = parse(nse.fetchIndexConstituentCsv(listUrl));
            total = rows.size();
            Set<String> have = onlyMissing ? new HashSet<>(jdbc.queryForList("SELECT DISTINCT upper(symbol) FROM industry_classification", String.class)) : Set.of();
            List<Object[]> args = rows.stream().filter(r -> !have.contains(r.symbol()))
                .map(r -> new Object[]{r.symbol(), effective, r.isin(), r.company(), r.industry(), userId}).toList();
            // One statement per batch and an upsert, so an uploaded classification of the same date is never deleted.
            jdbc.batchUpdate("INSERT INTO industry_classification(symbol,effective_from,isin,company_name,industry,uploaded_by) VALUES (?,?,?,?,?,?) "
                + "ON CONFLICT (symbol,effective_from) DO UPDATE SET isin=EXCLUDED.isin, company_name=EXCLUDED.company_name, macro_sector=NULL, sector=NULL, "
                + "industry=EXCLUDED.industry, basic_industry=NULL, uploaded_by=EXCLUDED.uploaded_by", args);
            saved = args.size();
            st.put("total", total); st.put("saved", saved); st.put("skipped_already_classified", total - saved);
            st.put("industries", rows.stream().map(Row::industry).distinct().count());
            st.put("traded_without_industry", jdbc.queryForObject("SELECT count(DISTINCT upper(b.symbol)) FROM broker_delivery_volumes b WHERE b.broker_name='nse' "
                + "AND b.series IN ('EQ','BE','BZ') AND b.trade_date=(SELECT max(trade_date) FROM broker_delivery_volumes WHERE broker_name='nse') "
                + "AND NOT EXISTS (SELECT 1 FROM industry_classification c WHERE c.symbol=upper(b.symbol))", Integer.class));
            st.put("step", "CALCULATING");
            status = Collections.unmodifiableMap(new LinkedHashMap<>(st));
            log(userId, "COMPLETED", total, saved, null);
            if (saved > 0) {
                try { pipeline.runAll("industry-fetch"); }
                catch (Exception e) {
                    st.put("warning", "The industries are saved, but the recalculation failed. Press Recalculate now.");
                    log.warn("[IndustryFetch] recalculation after the fetch failed: {}", e.getMessage());
                }
            }
            st.put("outcome", "COMPLETED");
            log.info("[IndustryFetch] {} stocks in NSE's list, {} saved, effective {}", total, saved, effective);
        } catch (Exception e) {
            String why = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            st.put("outcome", "FAILED"); st.put("message", why);
            log.warn("[IndustryFetch] failed: {}", why);
            try { log(userId, "FAILED", total, saved, why); } catch (Exception ignored) { log.warn("[IndustryFetch] the failure could not be written to upload_logs"); }
        } finally {
            st.put("running", false); st.put("step", ""); st.put("finished_at", DateUtil.now());
            status = Collections.unmodifiableMap(st);
            running.set(false);
        }
    }

    private void log(long userId, String outcome, int total, int saved, String error) {
        jdbc.update("INSERT INTO upload_logs(user_id,file_name,data_type,source,status,total_records,imported_records,failed_records,error_message,uploaded_at,created_at) "
            + "VALUES (?,'NSE Nifty Total Market list','INDUSTRY_CLASSIFICATION','NSE',?,?,?,0,?,now()::text,now()::text)", userId, outcome, total, saved, error);
    }
}
