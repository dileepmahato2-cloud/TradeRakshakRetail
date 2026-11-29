package com.traderakshak.service;

import jakarta.persistence.EntityManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Where the database's space actually goes, measured rather than estimated.
 *
 * <p>Built because the figures are consistently surprising and the surprises are actionable.
 * Measured on this installation on 2026-11-29:
 *
 * <ul>
 *   <li>{@code broker_market_candles} is 1935 MB, of which <b>992 MB is indexes</b> - more
 *       than the 943 MB heap they point into.</li>
 *   <li>A single unique index costs <b>413 MB</b>, because five of its six columns are
 *       low-cardinality strings repeated on all 3.27 million rows.</li>
 *   <li><b>316 MB</b> sits in six indexes with zero scans across five days of real traffic.</li>
 *   <li>434,644 dead tuples (11.7%) had accumulated because the table had <b>never been
 *       vacuumed</b> - autovacuum was on, but its thresholds are driven by modification
 *       counters that had been reset, so a table being mostly read never reached them.</li>
 * </ul>
 *
 * <p>This service only reports. Dropping an index or rewriting a table is a decision with
 * consequences a dashboard cannot weigh - an index unused for five days may still be the one a
 * month-end report depends on - so the numbers and the evidence are surfaced, and the action
 * stays with a person.
 */
@Service
public class StorageMonitorService {

    private static final Logger log = LoggerFactory.getLogger(StorageMonitorService.class);

    /** Tables holding market data, for the technical-storage total. */
    private static final List<String> TECHNICAL_TABLES = List.of(
        "broker_market_candles", "dhan_instruments", "broker_instruments", "stock_master",
        "tracked_stocks", "tracked_stock_prices", "live_price_quotes", "index_data",
        "stock_index_membership");

    private static final List<String> FUNDAMENTAL_TABLES = List.of(
        "fundamentals", "broker_fundamentals", "broker_corporate_actions");

    private static final List<String> INSTITUTIONAL_TABLES = List.of(
        "institutional_activity", "institutional_activity_revision", "institutional_code");

    /** Operational data: logs, jobs, scans. The only category a retention policy may trim. */
    private static final List<String> OPERATIONAL_TABLES = List.of(
        "data_fetch_logs", "activity_logs", "upload_logs", "dhan_historical_errors",
        "dhan_historical_jobs", "dhan_backfill_batches", "dw_operation",
        "dw_operation_checkpoint", "dw_quality_issue", "dw_quality_scan",
        "tracker_audit_log", "trading_audit_log", "config_audit_log", "ai_audit_log");

    private final EntityManager em;

    public StorageMonitorService(EntityManager em) {
        this.em = em;
    }

    /** Everything the storage panel shows, in one read. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> overview() {
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            Object total = em.createNativeQuery(
                "SELECT pg_database_size(current_database())").getSingleResult();
            out.put("database_bytes", ((Number) total).longValue());
            out.put("database_size", human(((Number) total).longValue()));
        } catch (Exception e) {
            log.warn("[Storage] Database size read failed: {}", e.getMessage());
        }

        List<Map<String, Object>> tables = tableSizes();
        out.put("tables", tables);

        long heap = 0, idx = 0;
        for (Map<String, Object> t : tables) {
            heap += num(t.get("heap_bytes"));
            idx += num(t.get("index_bytes"));
        }
        out.put("heap_bytes", heap);
        out.put("index_bytes", idx);
        out.put("heap_size", human(heap));
        out.put("index_size", human(idx));
        // The ratio that matters. Indexes larger than the data they point into is a signal,
        // not a rule - but it is the signal that found 316 MB of unused indexes here.
        out.put("index_to_heap_pct", heap > 0 ? Math.round(idx * 1000.0 / heap) / 10.0 : 0);

        out.put("technical_bytes", categoryBytes(tables, TECHNICAL_TABLES));
        out.put("fundamental_bytes", categoryBytes(tables, FUNDAMENTAL_TABLES));
        out.put("institutional_bytes", categoryBytes(tables, INSTITUTIONAL_TABLES));
        out.put("operational_bytes", categoryBytes(tables, OPERATIONAL_TABLES));
        out.put("technical_size", human(categoryBytes(tables, TECHNICAL_TABLES)));
        out.put("fundamental_size", human(categoryBytes(tables, FUNDAMENTAL_TABLES)));
        out.put("institutional_size", human(categoryBytes(tables, INSTITUTIONAL_TABLES)));
        out.put("operational_size", human(categoryBytes(tables, OPERATIONAL_TABLES)));

        out.put("unused_indexes", unusedIndexes());
        out.put("bloat", bloat());
        return out;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> tableSizes() {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            List<Object[]> rows = em.createNativeQuery(
                "SELECT c.relname, pg_relation_size(c.oid), pg_indexes_size(c.oid),"
              + "       pg_total_relation_size(c.oid), c.reltuples::bigint"
              + " FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace"
              + " WHERE n.nspname = 'public' AND c.relkind = 'r'"
              + " ORDER BY pg_total_relation_size(c.oid) DESC").getResultList();
            for (Object[] r : rows) {
                long h = num(r[1]), i = num(r[2]), t = num(r[3]);
                // Below a megabyte the row is noise on a 2 GB database; it would push the
                // tables that matter off the screen.
                if (t < 1_048_576L) continue;
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("table", String.valueOf(r[0]));
                m.put("heap_bytes", h);
                m.put("index_bytes", i);
                m.put("total_bytes", t);
                m.put("heap_size", human(h));
                m.put("index_size", human(i));
                m.put("total_size", human(t));
                m.put("rows", num(r[4]));
                m.put("index_heavier_than_data", i > h);
                out.add(m);
            }
        } catch (Exception e) {
            log.warn("[Storage] Table size read failed: {}", e.getMessage());
        }
        return out;
    }

    /**
     * Indexes nothing has used, with the evidence needed to judge them.
     *
     * <p>{@code scans} is reported beside the time statistics were last reset, because a zero
     * that covers two hours means nothing and a zero that covers five days means a great deal.
     * Reporting the count without its window is how an index a quarterly report needs gets
     * dropped on a Tuesday.
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> unusedIndexes() {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> items = new ArrayList<>();
        long wasted = 0;
        try {
            List<Object[]> rows = em.createNativeQuery(
                "SELECT i.relname, i.indexrelname, i.idx_scan,"
              + "       pg_relation_size(i.indexrelid), x.indisunique, x.indisprimary"
              + " FROM pg_stat_user_indexes i"
              + " JOIN pg_index x ON x.indexrelid = i.indexrelid"
              + " WHERE i.idx_scan = 0 AND pg_relation_size(i.indexrelid) > 1048576"
              + " ORDER BY pg_relation_size(i.indexrelid) DESC").getResultList();
            for (Object[] r : rows) {
                boolean unique = Boolean.TRUE.equals(r[4]);
                boolean primary = Boolean.TRUE.equals(r[5]);
                long bytes = num(r[3]);
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("table", String.valueOf(r[0]));
                m.put("index", String.valueOf(r[1]));
                m.put("scans", num(r[2]));
                m.put("bytes", bytes);
                m.put("size", human(bytes));
                // A unique or primary index enforces a constraint. It is not "unused" just
                // because nothing has read it - dropping it changes what the table permits.
                m.put("enforces_constraint", unique || primary);
                m.put("droppable", !(unique || primary));
                if (!(unique || primary)) wasted += bytes;
                items.add(m);
            }
            Object reset = em.createNativeQuery(
                "SELECT COALESCE(stats_reset::text, 'never') FROM pg_stat_database"
              + " WHERE datname = current_database()").getSingleResult();
            out.put("stats_reset", String.valueOf(reset));
            Object started = em.createNativeQuery(
                "SELECT pg_postmaster_start_time()::text").getSingleResult();
            out.put("counting_since", String.valueOf(started));
        } catch (Exception e) {
            log.warn("[Storage] Unused-index read failed: {}", e.getMessage());
        }
        out.put("indexes", items);
        out.put("reclaimable_bytes", wasted);
        out.put("reclaimable_size", human(wasted));
        out.put("note", "Scan counts are only as meaningful as the window they cover. An index "
                      + "unused for days may still be the one a month-end report depends on, so "
                      + "nothing is dropped automatically.");
        return out;
    }

    /** Dead tuples and when maintenance last ran. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> bloat() {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> items = new ArrayList<>();
        long dead = 0;
        boolean neverVacuumed = false;
        try {
            List<Object[]> rows = em.createNativeQuery(
                "SELECT relname, n_live_tup, n_dead_tup,"
              + "       COALESCE(last_vacuum::text, last_autovacuum::text, 'never'),"
              + "       COALESCE(last_analyze::text, last_autoanalyze::text, 'never')"
              + " FROM pg_stat_user_tables"
              + " WHERE n_dead_tup > 1000 OR n_live_tup > 100000"
              + " ORDER BY n_dead_tup DESC").getResultList();
            for (Object[] r : rows) {
                long live = num(r[1]), d = num(r[2]);
                dead += d;
                String vac = String.valueOf(r[3]);
                if ("never".equals(vac)) neverVacuumed = true;
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("table", String.valueOf(r[0]));
                m.put("live_rows", live);
                m.put("dead_rows", d);
                m.put("dead_pct", live + d > 0 ? Math.round(d * 1000.0 / (live + d)) / 10.0 : 0);
                m.put("last_vacuum", vac);
                m.put("last_analyze", String.valueOf(r[4]));
                items.add(m);
            }
        } catch (Exception e) {
            log.warn("[Storage] Bloat read failed: {}", e.getMessage());
        }
        out.put("tables", items);
        out.put("dead_rows_total", dead);
        out.put("never_vacuumed", neverVacuumed);
        out.put("advice", neverVacuumed
            ? "A table here has never been vacuumed or analysed. autovacuum is triggered by "
            + "modification counters, so a table that is mostly READ can sit un-maintained "
            + "indefinitely once those counters are reset - the planner then works without "
            + "statistics and dead rows are never reclaimed. Run VACUUM ANALYZE."
            : "Maintenance has run. Space from dead rows is reusable, though a plain VACUUM "
            + "does not return it to the operating system; that needs VACUUM FULL or REINDEX "
            + "with the application stopped.");
        return out;
    }

    private static long categoryBytes(List<Map<String, Object>> tables, List<String> names) {
        long n = 0;
        for (Map<String, Object> t : tables) {
            if (names.contains(String.valueOf(t.get("table")))) n += num(t.get("total_bytes"));
        }
        return n;
    }

    static String human(long bytes) {
        if (bytes <= 0) return "0 B";
        if (bytes >= 1_073_741_824L) return Math.round(bytes / 1_073_741_824.0 * 10) / 10.0 + " GB";
        if (bytes >= 1_048_576L) return Math.round(bytes / 1_048_576.0) + " MB";
        if (bytes >= 1024) return Math.round(bytes / 1024.0) + " KB";
        return bytes + " B";
    }

    private static long num(Object o) { return o instanceof Number n ? n.longValue() : 0L; }
}
