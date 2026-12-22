package com.traderakshak.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Loads daily index history from NSE's all-index close file.
 *
 * <p>One file per trading day carries every index at once — 135 of them in Aug 2025, 165 by Aug
 * 2026 — so a year of history is ~250 requests rather than one long download per index. It also
 * brings P/E, P/B and dividend yield, which the broker candle feed does not have at all.
 *
 * <p>Chosen over fetching each index separately through Dhan: 119 instruments × 13 monthly
 * batches against roughly 250 single files, and the Dhan route was leaving the headline indices
 * (NIFTY, BANKNIFTY, NIFTY 500) empty anyway.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IndexHistoryFetchService {

    private static final String URL =
        "https://nsearchives.nseindia.com/content/indices/ind_close_all_";
    private static final DateTimeFormatter FILE_DATE = DateTimeFormatter.ofPattern("ddMMyyyy");
    private static final DateTimeFormatter NSE_DATE =
        DateTimeFormatter.ofPattern("dd-MM-yyyy", Locale.ENGLISH);

    private final NseExchangeFetchService nseFetch;
    private final PlatformTransactionManager transactionManager;
    @PersistenceContext private EntityManager em;

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @Value("${indexclose.auto.enabled:true}")
    private boolean autoEnabled;

    /** How far back the catch-up looks for a session with no index closes. */
    @Value("${indexclose.auto.lookback.days:10}")
    private int autoLookbackDays;

    /** NSE publishes the day's all-index file in the evening; asking earlier only earns a 404. */
    @Value("${indexclose.auto.after:18:00}")
    private String autoAfter;

    /** Past dates NSE had no file for (holidays), so the hourly check does not ask again. */
    private final Set<LocalDate> noFileDates = ConcurrentHashMap.newKeySet();

    /**
     * Stores each session's official index closes - OHLC, volume and turnover for every NSE
     * index - without anyone pressing Fetch.
     *
     * <p>Until now index_data was filled only by hand, so on a normal day nothing about the
     * indices was stored at all. This runs hourly and asks only for what is MISSING: any weekday
     * in the last {@code indexclose.auto.lookback.days} with no rows, plus today once the file
     * is due. Polling for the gap rather than firing at one clock time is deliberate - a cron at
     * a fixed minute never fires on a machine that was asleep or a server that was restarting
     * then, and the day is simply lost. A missed evening is picked up on the next run.
     *
     * <p>Live intraday index bars (no volume - the feed has none for an index) are stored
     * separately by the live feed into broker_index_candles.
     */
    @Scheduled(initialDelayString = "${indexclose.auto.initial.delay.ms:180000}",
               fixedDelayString = "${indexclose.auto.interval.ms:3600000}")
    public void fetchMissingIndexCloses() {
        if (!autoEnabled) return;
        try {
            ZonedDateTime now = ZonedDateTime.now(IST);
            LocalDate today = now.toLocalDate();
            boolean todayDue = !now.toLocalTime().isBefore(parseTime(autoAfter));
            Set<String> stored = storedDates(today.minusDays(Math.max(1, autoLookbackDays)));

            for (LocalDate d = today.minusDays(Math.max(1, autoLookbackDays)); !d.isAfter(today); d = d.plusDays(1)) {
                if (d.getDayOfWeek().getValue() >= 6) continue;
                if (d.equals(today) && !todayDue) continue;
                if (stored.contains(d.toString()) || noFileDates.contains(d)) continue;

                Map<String, Object> r = fetchRange(d.toString(), d.toString());
                int fetched = ((Number) r.getOrDefault("days_fetched", 0)).intValue();
                int noFile = ((Number) r.getOrDefault("days_no_file", 0)).intValue();
                if (fetched > 0) {
                    log.info("[IndexClose] Stored NSE index closes for {}: {} row(s).", d, r.get("rows_written"));
                } else if (noFile > 0 && d.isBefore(today)) {
                    noFileDates.add(d);                    // holiday - stop asking
                    log.info("[IndexClose] No NSE index file for {} (market holiday).", d);
                } else if (Boolean.FALSE.equals(r.get("success"))) {
                    // Stop here: when NSE refuses one day it refuses them all (a blocked host, the
                    // site down), so asking for every other missing day only repeats the warning.
                    log.warn("[IndexClose] Index close fetch for {} failed; will retry next run: {}", d, r.get("failures"));
                    break;
                }
            }
        } catch (Exception e) {
            log.warn("[IndexClose] Automatic index close fetch failed: {}", e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private Set<String> storedDates(LocalDate from) {
        Set<String> out = new java.util.HashSet<>();
        for (Object o : em.createNativeQuery(
                "SELECT DISTINCT trade_date FROM index_data WHERE trade_date >= ?")
                .setParameter(1, from.toString()).getResultList()) {
            if (o != null) out.add(String.valueOf(o));
        }
        return out;
    }

    private static LocalTime parseTime(String hhmm) {
        try { return LocalTime.parse(hhmm); } catch (Exception e) { return LocalTime.of(18, 0); }
    }

    /**
     * Fetches every trading day in the range.
     *
     * <p>Weekends are skipped without a request. A holiday looks identical to a weekend from the
     * outside — the file simply is not published — so a 404 is recorded as "no file" and the run
     * carries on; treating it as an error would abort a year's load on the first Diwali.
     */
    public Map<String, Object> fetchRange(String fromDate, String toDate) {
        long started = System.currentTimeMillis();
        LocalDate from = LocalDate.parse(fromDate);
        LocalDate to = LocalDate.parse(toDate);
        if (to.isBefore(from)) { LocalDate s = from; from = to; to = s; }

        int daysFetched = 0, daysNoFile = 0, daysFailed = 0, rowsWritten = 0;
        List<String> failures = new ArrayList<>();

        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            int dow = d.getDayOfWeek().getValue();
            if (dow >= 6) continue;                       // no session, no file to ask for

            String url = URL + d.format(FILE_DATE) + ".csv";
            try {
                String csv = nseFetch.fetchIndexConstituentCsv(url);
                List<Map<String, Object>> rows = parse(csv, d);
                if (rows.isEmpty()) { daysNoFile++; continue; }
                rowsWritten += write(rows);
                daysFetched++;
            } catch (Exception e) {
                String msg = String.valueOf(e.getMessage());
                if (msg.contains("404")) {
                    daysNoFile++;                          // market holiday
                } else {
                    daysFailed++;
                    if (failures.size() < 10) failures.add(d + ": " + msg);
                    log.warn("Index close file for {} failed: {}", d, msg);
                }
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", daysFailed == 0);
        out.put("from", from.toString());
        out.put("to", to.toString());
        out.put("days_fetched", daysFetched);
        out.put("days_no_file", daysNoFile);
        out.put("days_failed", daysFailed);
        out.put("rows_written", rowsWritten);
        out.put("failures", failures);
        out.put("took_ms", System.currentTimeMillis() - started);
        out.put("message", daysFetched + " trading day(s) loaded, " + rowsWritten
            + " index row(s). " + daysNoFile + " day(s) had no file (holidays)."
            + (daysFailed > 0 ? " " + daysFailed + " day(s) failed." : ""));
        return out;
    }

    /**
     * Loads one day's index close file that the caller has already downloaded (Market Data Upload &
     * Backfill). Same parser and upsert as the hourly fetch; returns the rows written (0 = empty file).
     */
    public int loadCsv(String csv, LocalDate day) {
        List<Map<String, Object>> rows = parse(csv, day);
        return rows.isEmpty() ? 0 : write(rows);
    }

    /** Upserts on the table's existing (symbol, trade_date) key, so a re-run corrects rather than duplicates. */
    private int write(List<Map<String, Object>> rows) {
        return new TransactionTemplate(transactionManager).execute(tx -> {
            int n = 0;
            for (Map<String, Object> r : rows) {
                em.createNativeQuery(
                    "INSERT INTO index_data(index_name,symbol,trade_date,open,high,low,close,"
                  + "prev_close,change_pct,volume,turnover,pe,pb,div_yield,source) "
                  + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,'NSE') "
                  + "ON CONFLICT (symbol,trade_date) DO UPDATE SET "
                  + "index_name=EXCLUDED.index_name, open=EXCLUDED.open, high=EXCLUDED.high, "
                  + "low=EXCLUDED.low, close=EXCLUDED.close, prev_close=EXCLUDED.prev_close, "
                  + "change_pct=EXCLUDED.change_pct, volume=EXCLUDED.volume, "
                  + "turnover=EXCLUDED.turnover, pe=EXCLUDED.pe, pb=EXCLUDED.pb, "
                  + "div_yield=EXCLUDED.div_yield, source='NSE'")
                    .setParameter(1, r.get("index_name"))
                    .setParameter(2, r.get("symbol"))
                    .setParameter(3, r.get("trade_date"))
                    .setParameter(4, r.get("open"))
                    .setParameter(5, r.get("high"))
                    .setParameter(6, r.get("low"))
                    .setParameter(7, r.get("close"))
                    .setParameter(8, r.get("prev_close"))
                    .setParameter(9, r.get("change_pct"))
                    .setParameter(10, r.get("volume"))
                    .setParameter(11, r.get("turnover"))
                    .setParameter(12, r.get("pe"))
                    .setParameter(13, r.get("pb"))
                    .setParameter(14, r.get("div_yield"))
                    .executeUpdate();
                n++;
            }
            return n;
        });
    }

    /**
     * Parses the all-index CSV.
     *
     * <p>Columns are located by header name. NSE has widened this file over time — 135 indices in
     * Aug 2025, 165 now — and reading fixed positions would silently load turnover into volume the
     * first time a column is inserted.
     */
    private List<Map<String, Object>> parse(String csv, LocalDate expected) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (csv == null || csv.isBlank()) return out;
        String[] lines = csv.split("\\r?\\n");
        if (lines.length < 2) return out;

        List<String> h = split(lines[0]);
        int cName = col(h, "index name"), cDate = col(h, "index date");
        int cOpen = col(h, "open index value"), cHigh = col(h, "high index value");
        int cLow = col(h, "low index value"), cClose = col(h, "closing index value");
        int cChg = col(h, "points change"), cPct = col(h, "change(%)", "change (%)", "change%");
        int cVol = col(h, "volume"), cTurn = col(h, "turnover (rs. cr.)", "turnover");
        int cPe = col(h, "p/e"), cPb = col(h, "p/b"), cDy = col(h, "div yield");
        if (cName < 0 || cClose < 0) return out;   // not the file we expect - a block page, say

        for (int i = 1; i < lines.length; i++) {
            if (lines[i] == null || lines[i].isBlank()) continue;
            List<String> f = split(lines[i]);
            String name = txt(f, cName);
            if (name.isEmpty()) continue;
            Double close = num(f, cClose);
            if (close == null) continue;           // a row with no close is not a quote

            String date = expected.toString();
            String raw = txt(f, cDate);
            if (!raw.isEmpty()) {
                try { date = LocalDate.parse(raw, NSE_DATE).toString(); } catch (Exception ignored) {}
            }
            Double chg = num(f, cChg);

            Map<String, Object> r = new LinkedHashMap<>();
            r.put("index_name", name);
            r.put("symbol", key(name));
            r.put("trade_date", date);
            r.put("open", num(f, cOpen));
            r.put("high", num(f, cHigh));
            r.put("low", num(f, cLow));
            r.put("close", close);
            // NSE gives the points move, not the previous close. Deriving it here means the
            // stored row can answer "what did it close at yesterday" without a self-join.
            r.put("prev_close", chg == null ? null : Math.round((close - chg) * 100.0) / 100.0);
            r.put("change_pct", num(f, cPct));
            r.put("volume", num(f, cVol));
            r.put("turnover", num(f, cTurn));
            r.put("pe", num(f, cPe));
            r.put("pb", num(f, cPb));
            r.put("div_yield", num(f, cDy));
            out.add(r);
        }
        return out;
    }

    /**
     * A stable key for an index name.
     *
     * <p>NSE writes "Nifty 50" where Dhan lists "NIFTY", and NSE's own capitalisation drifts
     * between files ("NIFTY BANK" and "Nifty Bank" both appear). Upper-casing and stripping
     * spaces gives one key per index, which is what the unique constraint needs.
     */
    private String key(String name) {
        return name.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
    }

    private int col(List<String> header, String... names) {
        for (int i = 0; i < header.size(); i++) {
            String h = header.get(i).trim().toLowerCase(Locale.ROOT).replace("\"", "");
            for (String n : names) if (h.equals(n)) return i;
        }
        return -1;
    }

    private String txt(List<String> f, int i) {
        if (i < 0 || i >= f.size()) return "";
        return f.get(i).trim().replaceAll("^\"|\"$", "").trim();
    }

    private Double num(List<String> f, int i) {
        String s = txt(f, i).replace(",", "");
        if (s.isEmpty() || s.equals("-") || s.equalsIgnoreCase("NA")) return null;
        try { return Double.parseDouble(s); } catch (Exception e) { return null; }
    }

    private List<String> split(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean q = false;
        for (char ch : line.toCharArray()) {
            if (ch == '"') q = !q;
            else if (ch == ',' && !q) { out.add(cur.toString()); cur.setLength(0); }
            else cur.append(ch);
        }
        out.add(cur.toString());
        return out;
    }

    /** What index history is stored, so the screen can show the gap before a fetch is started. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> coverage() {
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            Object[] r = (Object[]) em.createNativeQuery(
                "SELECT COUNT(*), COUNT(DISTINCT symbol), COUNT(DISTINCT trade_date), "
              + "MIN(trade_date), MAX(trade_date) FROM index_data").getSingleResult();
            out.put("rows", r[0]);
            out.put("indices", r[1]);
            out.put("trading_days", r[2]);
            out.put("first_date", r[3]);
            out.put("last_date", r[4]);
        } catch (Exception e) {
            out.put("rows", 0);
            out.put("error", e.getMessage());
        }
        return out;
    }
}
