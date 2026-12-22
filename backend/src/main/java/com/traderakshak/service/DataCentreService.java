package com.traderakshak.service;

import com.traderakshak.broker.BrokerPreferenceService;
import com.traderakshak.entity.User;
import com.traderakshak.util.DateUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.File;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.TemporalAdjusters;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The Data Warehouse as business centres (D:\System Devlopment logic for data wherehouse.txt):
 * the overview figures (section 1), database maintenance (section 7), broker data (section 9) and
 * the daily / weekly / monthly backup schedule (section 8). Everything else the centres show comes
 * from the services the Data Warehouse already had.
 *
 * <p>Every figure is measured. Where something cannot be measured it is null with a reason, never a
 * stand-in number. Table names stay on the server: the screen gets business labels.
 */
@Slf4j
@Service
public class DataCentreService {

    /** Business labels for the tables an administrator may see in maintenance. Anything else is humanised. */
    private static final Map<String, String> LABELS = Map.ofEntries(
        Map.entry("broker_market_candles", "Stock and F&O candles"),
        Map.entry("broker_index_candles", "Index candles (live)"),
        Map.entry("index_data", "Index closes"),
        Map.entry("stock_master", "Instrument master"),
        Map.entry("dhan_instruments", "Broker instrument list"),
        Map.entry("dhan_historical_errors", "Backfill error log"),
        Map.entry("dhan_historical_jobs", "Backfill jobs"),
        Map.entry("dhan_backfill_batches", "Backfill batches"),
        Map.entry("live_price_quotes", "Live prices"),
        Map.entry("live_price_subscriptions", "Live price watch list"),
        Map.entry("live_price_service_events", "Live price service events"),
        Map.entry("tracked_stocks", "Tracked stocks"),
        Map.entry("tracked_stock_prices", "Tracked stock prices"),
        Map.entry("stock_upload_history", "Stock upload history"),
        Map.entry("stock_index_membership", "Index membership"),
        Map.entry("fundamentals", "Fundamentals"),
        Map.entry("institutional_activity", "FII / DII activity"),
        Map.entry("notification_delivery_log", "Notification outbox"),
        Map.entry("audit_log", "Audit trail"),
        Map.entry("users", "Logins"));

    private static final List<String> TECHNICAL = List.of("broker_market_candles", "broker_index_candles", "index_data");
    private static final List<String> FUNDAMENTAL = List.of("fundamentals", "broker_fundamentals", "broker_corporate_actions",
        "institutional_activity", "fii_dii_data", "broker_fii_dii_flows");
    /** What the schedule backs up: the market data, in the backup service's own list of tables. */
    private static final List<String> SCHEDULED_TARGETS = List.of("broker_market_candles", "broker_index_candles", "index_data", "institutional_activity");

    private final JdbcTemplate jdbc;
    private final StorageMonitorService storage;
    private final MarketBackupService backups;
    private final BrokerPreferenceService brokerPrefs;
    private final BackupCatalogueService catalogue;
    private final AuditLog audit;
    private final AtomicBoolean optimising = new AtomicBoolean(false);
    private volatile Map<String, Object> lastOptimise = null;
    private volatile Map<String, Object> overviewCache;
    private volatile long overviewAt;

    public DataCentreService(JdbcTemplate jdbc, StorageMonitorService storage, MarketBackupService backups,
                             BrokerPreferenceService brokerPrefs, BackupCatalogueService catalogue, AuditLog audit) {
        this.catalogue = catalogue;
        this.jdbc = jdbc;
        this.storage = storage;
        this.backups = backups;
        this.brokerPrefs = brokerPrefs;
        this.audit = audit;
    }

    // ── Section 1: overview ──────────────────────────────────────────────────────

    public Map<String, Object> overview(boolean refresh) {
        Map<String, Object> cached = overviewCache;
        if (!refresh && cached != null && System.currentTimeMillis() - overviewAt < 60_000) return cached;
        Map<String, Object> out = new LinkedHashMap<>();
        String today = DateUtil.today();

        out.put("total_symbols", count("stock_master"));
        Long technical = sum(TECHNICAL);
        out.put("technical_records", technical);
        out.put("fundamental_records", sum(FUNDAMENTAL));
        Long live = null;
        if (exists("broker_market_candles")) live = jdbc.queryForObject("SELECT COUNT(*) FROM broker_market_candles WHERE trade_date = ?", Long.class, today);
        Long liveIdx = exists("broker_index_candles") ? jdbc.queryForObject("SELECT COUNT(*) FROM broker_index_candles WHERE trade_date = ?", Long.class, today) : null;
        Long liveRecords = live == null && liveIdx == null ? null : (live == null ? 0 : live) + (liveIdx == null ? 0 : liveIdx);
        out.put("live_records", liveRecords);
        out.put("historical_records", technical == null ? null : technical - (liveRecords == null ? 0 : liveRecords));
        out.put("live_note", "Candles dated today (" + today + "); everything older counts as historical.");

        out.put("connected_brokers", exists("broker_connection")
            ? jdbc.queryForObject("SELECT COUNT(*) FROM broker_connection WHERE deleted_at IS NULL AND UPPER(COALESCE(status, '')) IN ('OK', 'CONNECTED', 'VERIFIED', 'ACTIVE')", Long.class)
            : null);

        Map<String, Object> backfill = latestBackfill();
        out.put("backfill", backfill);
        Long openMissing = exists("dw_quality_issue")
            ? jdbc.queryForObject("SELECT COUNT(*) FROM dw_quality_issue WHERE status NOT IN ('RESOLVED', 'IGNORED') AND UPPER(issue_type) LIKE '%MISSING%'", Long.class)
            : null;
        Long backfillMissing = backfill == null ? null : num(backfill.get("skipped")) + num(backfill.get("failed"));
        out.put("missing_data_count", openMissing == null && backfillMissing == null ? null : (openMissing == null ? 0 : openMissing) + (backfillMissing == null ? 0 : backfillMissing));
        out.put("missing_note", "Open missing-data issues from the last quality check, plus stocks the last backfill skipped or failed.");

        out.put("last_backup", lastBackup());
        out.put("last_restore", lastRestore());

        Long dbBytes = jdbc.queryForObject("SELECT pg_database_size(current_database())", Long.class);
        out.put("storage_used_bytes", dbBytes);
        out.put("storage_used", human(dbBytes));
        File disk = new File(".").getAbsoluteFile();
        long free = disk.getUsableSpace();
        out.put("storage_available_bytes", free > 0 ? free : null);
        out.put("storage_available", free > 0 ? human(free) : null);
        out.put("storage_note", "Used: the database. Available: free space on the disk the application runs from.");

        out.put("health", health());
        out.put("measured_at", DateUtil.now());
        overviewCache = out;
        overviewAt = System.currentTimeMillis();
        return out;
    }

    private Map<String, Object> latestBackfill() {
        if (!exists("dhan_historical_jobs")) return null;
        List<Map<String, Object>> r = jdbc.queryForList("SELECT id, status, total_instruments, processed_instruments, successful_instruments, "
            + "skipped_instruments, failed_instruments, imported_candles, total_chunks, processed_chunks, failed_chunks, from_date, to_date, "
            + "current_symbol, message, started_at, completed_at, updated_at, COALESCE(already_complete_instruments, 0) AS already_complete_instruments "
            + "FROM dhan_historical_jobs ORDER BY id DESC LIMIT 1");
        if (r.isEmpty()) return null;
        Map<String, Object> j = r.get(0);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", j.get("id"));
        m.put("status", j.get("status"));
        long total = num(j.get("total_instruments")), done = num(j.get("processed_instruments"));
        m.put("total", total);
        m.put("processed", done);
        m.put("pct", total > 0 ? Math.round(done * 1000.0 / total) / 10.0 : null);
        // Task 7: "completed" is stocks actually updated; stocks that already held the range are counted apart.
        m.put("completed", num(j.get("successful_instruments")));
        m.put("already_complete", num(j.get("already_complete_instruments")));
        m.put("pending", Math.max(0, total - done));
        m.put("skipped", num(j.get("skipped_instruments")));
        m.put("failed", num(j.get("failed_instruments")));
        m.put("candles", num(j.get("imported_candles")));
        m.put("chunks_total", num(j.get("total_chunks")));
        m.put("chunks_done", num(j.get("processed_chunks")));
        m.put("chunks_failed", num(j.get("failed_chunks")));
        m.put("from", j.get("from_date"));
        m.put("to", j.get("to_date"));
        m.put("current", j.get("current_symbol"));
        m.put("message", j.get("message"));
        m.put("started_at", j.get("started_at"));
        m.put("completed_at", j.get("completed_at"));
        m.put("updated_at", j.get("updated_at"));
        return m;
    }

    private Map<String, Object> lastBackup() {
        List<Map<String, Object>> all = new ArrayList<>();
        if (exists("backup_set"))
            all.addAll(jdbc.queryForList("SELECT to_char(created_at AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM-DD HH24:MI') AS at, status, reason AS kind, rows "
                + "FROM backup_set ORDER BY created_at DESC LIMIT 1"));
        if (exists("backup_registry"))
            all.addAll(jdbc.queryForList("SELECT LEFT(created_at, 16) AS at, status, 'DATABASE' AS kind, NULL::bigint AS rows FROM backup_registry ORDER BY created_at DESC LIMIT 1"));
        // The full database archives (pg_dump) that BACKUP-DATABASE.bat and the start scripts write.
        try {
            Object dumps = catalogue.catalogue().get("dumps");
            if (dumps instanceof List<?> l && !l.isEmpty() && l.get(0) instanceof Map<?, ?> d && d.get("modified") != null) {
                String at = java.time.Instant.parse(d.get("modified").toString()).atZone(java.time.ZoneId.of("Asia/Kolkata"))
                    .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("at", at);
                m.put("status", Boolean.TRUE.equals(d.get("suspect_small")) ? "SUSPECT" : "AVAILABLE");
                m.put("kind", "DATABASE_ARCHIVE");
                m.put("rows", null);
                all.add(m);
            }
        } catch (Exception e) {
            log.debug("[DataCentre] Archive catalogue not read: {}", e.getMessage());
        }
        return all.stream().filter(m -> m.get("at") != null).max(Comparator.comparing(m -> m.get("at").toString())).orElse(null);
    }

    private Map<String, Object> lastRestore() {
        if (!exists("data_hub_request")) return null;
        List<Map<String, Object>> r = jdbc.queryForList("SELECT to_char(COALESCE(decided_at, requested_at), 'YYYY-MM-DD HH24:MI') AS at, status, result "
            + "FROM data_hub_request WHERE action = 'RESTORE' ORDER BY COALESCE(decided_at, requested_at) DESC LIMIT 1");
        return r.isEmpty() ? null : r.get(0);
    }

    /**
     * A database health score from measured parts only. Each part earns 0, half or full points; a part
     * that cannot be measured is left out and the score is taken over the parts that were.
     */
    Map<String, Object> health() {
        List<Map<String, Object>> parts = new ArrayList<>();

        Map<String, Object> b = lastBackup();
        if (b == null) parts.add(part("Recent backup", null, "No backup on record"));
        else {
            LocalDate d = LocalDate.parse(b.get("at").toString().substring(0, 10));
            long days = java.time.temporal.ChronoUnit.DAYS.between(d, DateUtil.todayDate());
            parts.add(part("Recent backup", days <= 7 ? 2 : days <= 30 ? 1 : 0, "Last backup " + days + " day(s) ago"));
        }

        if (exists("dw_operation")) {
            Long failed = jdbc.queryForObject("SELECT COUNT(*) FROM dw_operation WHERE UPPER(status) LIKE '%FAIL%' AND created_at > now() - interval '1 day'", Long.class);
            long f = failed == null ? 0 : failed;
            parts.add(part("Failed data jobs (24 h)", f == 0 ? 2 : f <= 3 ? 1 : 0, f + " failed"));
        }

        if (exists("dw_quality_scan") && exists("dw_quality_issue")) {
            Long scans = jdbc.queryForObject("SELECT COUNT(*) FROM dw_quality_scan", Long.class);
            if (scans == null || scans == 0) parts.add(part("Open quality issues", null, "No quality check has run yet"));
            else {
                Long open = jdbc.queryForObject("SELECT COUNT(*) FROM dw_quality_issue WHERE status NOT IN ('RESOLVED', 'IGNORED')", Long.class);
                long o = open == null ? 0 : open;
                parts.add(part("Open quality issues", o == 0 ? 2 : o <= 50 ? 1 : 0, o + " open"));
            }
        }

        Map<String, Object> dead = jdbc.queryForMap("SELECT COALESCE(SUM(n_live_tup), 0) AS live, COALESCE(SUM(n_dead_tup), 0) AS dead FROM pg_stat_user_tables");
        long liveT = num(dead.get("live")), deadT = num(dead.get("dead"));
        if (liveT + deadT == 0) parts.add(part("Space waiting to be reclaimed", null, "No row statistics yet (they reset after a restart)"));
        else {
            double pct = deadT * 100.0 / (liveT + deadT);
            parts.add(part("Space waiting to be reclaimed", pct < 10 ? 2 : pct < 25 ? 1 : 0, String.format(Locale.ROOT, "%.1f%% of rows are deleted copies", pct)));
        }

        Map<String, Object> cache = jdbc.queryForMap("SELECT COALESCE(SUM(blks_hit), 0) AS hit, COALESCE(SUM(blks_read), 0) AS read FROM pg_stat_database WHERE datname = current_database()");
        long hit = num(cache.get("hit")), read = num(cache.get("read"));
        if (hit + read == 0) parts.add(part("Reads served from memory", null, "No read statistics yet"));
        else {
            double pct = hit * 100.0 / (hit + read);
            parts.add(part("Reads served from memory", pct >= 99 ? 2 : pct >= 95 ? 1 : 0, String.format(Locale.ROOT, "%.1f%%", pct)));
        }

        int earned = 0, possible = 0;
        for (Map<String, Object> p : parts) {
            if (p.get("points") == null) continue;
            earned += (Integer) p.get("points");
            possible += 2;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("score", possible == 0 ? null : Math.round(earned * 100.0 / possible));
        out.put("parts", parts);
        out.put("rule", "Each measured part scores 0, 1 or 2; the score is points earned out of points possible, as a percentage.");
        return out;
    }

    private static Map<String, Object> part(String name, Integer points, String detail) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("points", points);
        m.put("status", points == null ? "NOT_MEASURED" : points == 2 ? "GOOD" : points == 1 ? "WATCH" : "ACTION");
        m.put("detail", detail);
        return m;
    }

    // ── Section 7: database maintenance ──────────────────────────────────────────

    public Map<String, Object> maintenance() {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> areas = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT relname, n_live_tup, n_dead_tup, "
                + "to_char(GREATEST(last_vacuum, last_autovacuum) AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM-DD HH24:MI') AS vacuumed, "
                + "to_char(GREATEST(last_analyze, last_autoanalyze) AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM-DD HH24:MI') AS analysed, "
                + "pg_total_relation_size(relid) AS bytes FROM pg_stat_user_tables ORDER BY pg_total_relation_size(relid) DESC LIMIT 15")) {
            Map<String, Object> m = new LinkedHashMap<>();
            long liveT = num(r.get("n_live_tup")), deadT = num(r.get("n_dead_tup"));
            m.put("area", label((String) r.get("relname")));
            m.put("rows", liveT);
            m.put("dead_rows", deadT);
            m.put("dead_pct", liveT + deadT > 0 ? Math.round(deadT * 1000.0 / (liveT + deadT)) / 10.0 : null);
            m.put("size", human(num(r.get("bytes"))));
            m.put("last_vacuum", r.get("vacuumed"));
            m.put("last_analyse", r.get("analysed"));
            areas.add(m);
        }
        out.put("vacuum", areas);

        Map<String, Object> st = storage.overview();
        out.put("database_size", st.get("database_size"));
        out.put("data_size", st.get("heap_size"));
        out.put("index_size", st.get("index_size"));
        out.put("index_to_data_pct", st.get("index_to_heap_pct"));
        Object unused = st.get("unused_indexes");
        out.put("unused_indexes", unused instanceof Collection<?> c ? c.size() : 0);
        Object bloat = st.get("bloat");
        out.put("bloat_areas", bloat instanceof Collection<?> c ? c.size() : 0);

        Long partitioned = jdbc.queryForObject("SELECT COUNT(*) FROM pg_partitioned_table", Long.class);
        out.put("partitioned_tables", partitioned);
        out.put("partition_note", partitioned == null || partitioned == 0
            ? "No data is partitioned. Partitioning the candle store by month is planned in design v5 section 7.3; it needs a planned migration and a maintenance window, so it is not offered as a button."
            : partitioned + " partitioned area(s).");

        Map<String, Object> conn = jdbc.queryForMap("SELECT (SELECT COUNT(*) FROM pg_stat_activity WHERE datname = current_database()) AS used, "
            + "current_setting('max_connections')::int AS max_conn, "
            + "(SELECT COALESCE(MAX(EXTRACT(EPOCH FROM now() - query_start))::bigint, 0) FROM pg_stat_activity WHERE datname = current_database() AND state = 'active' AND pid <> pg_backend_pid()) AS longest");
        out.put("connections", conn.get("used"));
        out.put("max_connections", conn.get("max_conn"));
        out.put("longest_query_seconds", conn.get("longest"));
        out.put("health", health());
        out.put("optimising", optimising.get());
        out.put("last_optimise", lastOptimise);
        return out;
    }

    /**
     * VACUUM (ANALYZE) over the whole database, on its own thread. Fixed text: no table name comes
     * from the request. It reclaims space from deleted rows and refreshes planner statistics; it never
     * locks out readers or writers (it is not VACUUM FULL).
     */
    public Map<String, Object> optimise(User u) {
        if (!optimising.compareAndSet(false, true)) throw new IllegalStateException("Database optimisation is already running.");
        String started = DateUtil.now();
        audit.record(u, "DATA_DB_OPTIMISE_STARTED", "DATABASE", null, "Database optimisation", null, Map.of("started_at", started));
        Thread t = new Thread(() -> {
            long t0 = System.currentTimeMillis();
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("started_at", started);
            try {
                jdbc.execute("VACUUM (ANALYZE)");
                res.put("status", "DONE");
                res.put("message", "Space from deleted rows marked for reuse and statistics refreshed.");
            } catch (Exception e) {
                res.put("status", "FAILED");
                res.put("message", e.getMessage());
                log.warn("[DataCentre] VACUUM (ANALYZE) failed: {}", e.getMessage());
            } finally {
                res.put("seconds", (System.currentTimeMillis() - t0) / 1000);
                res.put("finished_at", DateUtil.now());
                lastOptimise = res;
                optimising.set(false);
                audit.record(u, "DATA_DB_OPTIMISE_" + res.get("status"), "DATABASE", null, "Database optimisation", null, res);
            }
        }, "data-centre-optimise");
        t.setDaemon(true);
        t.start();
        return Map.of("message", "Database optimisation started. It runs in the background; this page shows when it finishes.");
    }

    // ── Section 9: broker data ───────────────────────────────────────────────────

    private volatile List<Map<String, Object>> brokerRecordsCache;
    private volatile long brokerRecordsAt;

    public Map<String, Object> brokers(User u) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("connections", exists("broker_connection") ? jdbc.queryForList(
            "SELECT c.id, COALESCE(b.name, c.broker_code) AS broker, c.label, c.status, "
            + "to_char(c.last_test_at, 'YYYY-MM-DD HH24:MI') AS last_test_at, c.last_test_message, "
            + "to_char(c.token_expires_at, 'YYYY-MM-DD HH24:MI') AS token_expires_at, "
            + "CASE WHEN c.token_expires_at IS NULL THEN NULL WHEN c.token_expires_at < now() THEN 'EXPIRED' ELSE 'VALID' END AS token_state "
            + "FROM broker_connection c LEFT JOIN broker b ON b.code = c.broker_code WHERE c.deleted_at IS NULL ORDER BY c.id") : List.of());
        try {
            var p = brokerPrefs.get(u.getId());
            Map<String, Object> roles = new LinkedHashMap<>();
            roles.put("trading", p.tradingBroker());
            roles.put("market_data", p.marketDataBroker());
            roles.put("backfill", p.backfillBroker());
            out.put("roles", roles);
        } catch (Exception e) {
            out.put("roles", null);
        }
        out.put("limits", exists("broker") ? jdbc.queryForList(
            "SELECT b.name AS broker, b.status, b.token_lifetime, b.static_ip_rule, "
            + "(SELECT string_agg(DISTINCT c.max_history_note, '; ') FROM broker_api_capabilities c WHERE LOWER(c.broker_name) = LOWER(b.code) AND c.max_history_note IS NOT NULL) AS history_limit "
            + "FROM broker b ORDER BY b.sort_order NULLS LAST, b.name") : List.of());
        if (brokerRecordsCache == null || System.currentTimeMillis() - brokerRecordsAt > 300_000) {
            brokerRecordsCache = exists("broker_market_candles") ? jdbc.queryForList(
                "SELECT COALESCE(broker_name, 'Unknown') AS broker, COUNT(*) AS records, COUNT(DISTINCT symbol) AS symbols, MIN(trade_date) AS first_day, MAX(trade_date) AS last_day "
                + "FROM broker_market_candles GROUP BY COALESCE(broker_name, 'Unknown') ORDER BY 2 DESC") : List.of();
            brokerRecordsAt = System.currentTimeMillis();
        }
        out.put("records", brokerRecordsCache);
        out.put("failures", exists("broker_api_log") ? jdbc.queryForList(
            "SELECT LEFT(created_at::text, 16) AS at, broker, operation, status, response_code, message FROM broker_api_log "
            + "WHERE UPPER(COALESCE(status, '')) NOT IN ('OK', 'SUCCESS', 'SENT') ORDER BY created_at DESC LIMIT 25") : List.of());
        out.put("switches", exists("broker_failover_log") ? jdbc.queryForList(
            "SELECT LEFT(created_at::text, 16) AS at, role, operation, from_broker, to_broker, reason FROM broker_failover_log ORDER BY created_at DESC LIMIT 25") : List.of());
        return out;
    }

    // ── Section 10: audit and history ────────────────────────────────────────────

    /** Data actions from the audit trail, labelled by what they did; plus backfill, API and error history. */
    public Map<String, Object> history(String kind) {
        Map<String, Object> out = new LinkedHashMap<>();
        String k = kind == null ? "ALL" : kind.toUpperCase(Locale.ROOT);
        // Fixed patterns per filter: what was changed, imported, deleted or restored.
        String pattern = switch (k) {
            case "IMPORTED" -> "DATA_%(IMPORT|UPLOAD|FETCH|BACKFILL)%";
            case "DELETED" -> "DATA_%(DELETE|REMOVE|CLEAN|CLEAR|PURGE)%";
            case "RESTORED" -> "DATA_%(RESTORE|ROLLBACK)%";
            default -> "(DATA_|BROKER_|DATA_HUB_|TELEGRAM_)%";
        };
        out.put("changes", exists("audit_log") ? jdbc.queryForList(
            "SELECT to_char(at AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM-DD HH24:MI') AS at, COALESCE(actor_name, 'System') AS who, actor_role AS role, "
            + "action, target_name AS what, detail::text AS detail FROM audit_log WHERE action ~ ('^' || ?) ORDER BY at DESC LIMIT 100",
            pattern.replace("%", ".*")) : List.of());
        out.put("backfills", exists("dhan_historical_jobs") ? jdbc.queryForList(
            "SELECT j.id, j.status, j.from_date, j.to_date, j.total_instruments, j.successful_instruments, "
            + "COALESCE(j.already_complete_instruments, 0) AS already_complete_instruments, j.failed_instruments, j.skipped_instruments, "
            + "j.imported_candles, LEFT(j.started_at, 16) AS started_at, LEFT(j.completed_at, 16) AS completed_at, u.name AS started_by "
            + "FROM dhan_historical_jobs j LEFT JOIN users u ON u.id = j.user_id ORDER BY j.id DESC LIMIT 30") : List.of());
        out.put("operations", exists("dw_operation") ? jdbc.queryForList(
            "SELECT o.operation_code AS code, o.data_category AS category, o.data_type AS data, o.operation_type AS kind, o.provider, o.status, "
            + "o.records_saved, o.records_failed, to_char(o.started_at, 'YYYY-MM-DD HH24:MI') AS started_at, to_char(o.completed_at, 'YYYY-MM-DD HH24:MI') AS completed_at, "
            + "u.name AS started_by FROM dw_operation o LEFT JOIN users u ON u.id = o.user_id ORDER BY o.id DESC LIMIT 50") : List.of());
        out.put("api", exists("broker_api_log") ? jdbc.queryForList(
            "SELECT LEFT(created_at::text, 16) AS at, broker, operation, status, response_code, message FROM broker_api_log ORDER BY created_at DESC LIMIT 50") : List.of());
        List<Map<String, Object>> errors = new ArrayList<>();
        if (exists("data_fetch_logs"))
            errors.addAll(jdbc.queryForList("SELECT LEFT(created_at::text, 16) AS at, data_type AS data, source, error_code AS code, message "
                + "FROM data_fetch_logs WHERE UPPER(COALESCE(status, '')) LIKE '%FAIL%' OR error_code IS NOT NULL ORDER BY created_at DESC LIMIT 40"));
        if (exists("dhan_historical_errors"))
            errors.addAll(jdbc.queryForList("SELECT LEFT(created_at::text, 16) AS at, symbol AS data, 'Backfill' AS source, error_code AS code, error_message AS message "
                + "FROM dhan_historical_errors ORDER BY id DESC LIMIT 40"));
        errors.sort(Comparator.comparing((Map<String, Object> m) -> String.valueOf(m.get("at"))).reversed());
        out.put("errors", errors.size() > 60 ? errors.subList(0, 60) : errors);
        return out;
    }

    // ── Section 8: backup schedule ───────────────────────────────────────────────

    public List<Map<String, Object>> schedule() {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT s.kind, s.enabled, s.last_period, to_char(s.last_run_at AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM-DD HH24:MI') AS last_run_at, "
            + "s.last_message, u.name AS updated_by_name, to_char(s.updated_at AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM-DD HH24:MI') AS updated_at "
            + "FROM dw_backup_schedule s LEFT JOIN users u ON u.id = s.updated_by ORDER BY CASE s.kind WHEN 'DAILY' THEN 1 WHEN 'WEEKLY' THEN 2 ELSE 3 END");
        LocalDate today = DateUtil.todayDate();
        for (Map<String, Object> r : rows) {
            Period p = periodFor((String) r.get("kind"), today);
            r.put("next_period", p.key());
            r.put("covers", p.from() + " to " + p.to());
            r.put("rule", switch ((String) r.get("kind")) {
                case "DAILY" -> "Each morning: the previous day's market data.";
                case "WEEKLY" -> "Each Monday: the previous Monday to Sunday.";
                default -> "On the 1st: the whole previous month.";
            });
        }
        return rows;
    }

    public List<Map<String, Object>> saveSchedule(User u, Map<String, Object> req) {
        Map<String, Object> before = new LinkedHashMap<>();
        for (Map<String, Object> r : schedule()) before.put((String) r.get("kind"), r.get("enabled"));
        Map<String, Object> changed = new LinkedHashMap<>();
        for (String kind : List.of("DAILY", "WEEKLY", "MONTHLY")) {
            Object v = req.get(kind.toLowerCase(Locale.ROOT));
            if (!(v instanceof Boolean on)) continue;
            if (on.equals(before.get(kind))) continue;
            jdbc.update("UPDATE dw_backup_schedule SET enabled = ?, updated_by = ?, updated_at = now() WHERE kind = ?", on, u.getId(), kind);
            changed.put(kind, Map.of("from", before.get(kind), "to", on));
        }
        if (!changed.isEmpty()) audit.record(u, "DATA_BACKUP_SCHEDULE_SAVED", "BACKUP_SCHEDULE", null, "Backup schedule", null, changed);
        return schedule();
    }

    record Period(String key, LocalDate from, LocalDate to) {}

    /** The period a schedule backs up next: always one that has already ended. */
    static Period periodFor(String kind, LocalDate today) {
        return switch (kind) {
            case "DAILY" -> { LocalDate d = today.minusDays(1); yield new Period(d.toString(), d, d); }
            case "WEEKLY" -> {
                LocalDate mon = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(1);
                yield new Period(mon.toString(), mon, mon.plusDays(6));
            }
            default -> {
                YearMonth m = YearMonth.from(today).minusMonths(1);
                yield new Period(m.toString(), m.atDay(1), m.atEndOfMonth());
            }
        };
    }

    /**
     * Every 15 minutes: any switched-on schedule whose latest ended period has not been backed up yet
     * runs now. Polling for the gap, not the clock, so a machine that slept through the night still
     * takes yesterday's backup when it wakes.
     */
    @Scheduled(fixedDelay = 15 * 60_000L, initialDelay = 5 * 60_000L)
    public void runDueSchedules() {
        try {
            LocalDate today = DateUtil.todayDate();
            for (Map<String, Object> r : jdbc.queryForList("SELECT kind, last_period FROM dw_backup_schedule WHERE enabled")) {
                String kind = (String) r.get("kind");
                Period p = periodFor(kind, today);
                if (p.key().equals(r.get("last_period"))) continue;
                runSchedule(kind, p);
            }
        } catch (Exception e) {
            log.warn("[DataCentre] Backup schedule check failed: {}", e.getMessage());
        }
    }

    void runSchedule(String kind, Period p) {
        long owner = jdbc.queryForList("SELECT id FROM users WHERE role_code = 'SUPER_ADMIN' ORDER BY id LIMIT 1", Long.class).stream().findFirst().orElse(1L);
        List<String> started = new ArrayList<>();
        List<String> empty = new ArrayList<>();
        for (String table : SCHEDULED_TARGETS) {
            try {
                Object rows = backups.preview(table, p.from().toString(), p.to().toString(), null, null, null).get("rows");
                if (num(rows) == 0) { empty.add(label(table)); continue; }
                backups.startScheduled(owner, table, p.from(), p.to(), kind);
                started.add(label(table) + " (" + num(rows) + " rows)");
            } catch (Exception e) {
                empty.add(label(table) + ": " + e.getMessage());
            }
        }
        String msg = started.isEmpty() ? "Nothing to back up for " + p.from() + " to " + p.to() + "."
            : "Started: " + String.join(", ", started) + (empty.isEmpty() ? "" : ". No rows: " + String.join(", ", empty)) + ".";
        jdbc.update("UPDATE dw_backup_schedule SET last_period = ?, last_run_at = now(), last_message = ? WHERE kind = ?", p.key(), msg, kind);
        log.info("[DataCentre] {} backup for {}: {}", kind, p.key(), msg);
    }

    // ── helpers ──────────────────────────────────────────────────────────────────

    static String label(String table) {
        if (table == null) return "";
        String known = LABELS.get(table);
        if (known != null) return known;
        String s = table.replace('_', ' ').trim();
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private boolean exists(String table) {
        Boolean b = jdbc.queryForObject("SELECT to_regclass(?) IS NOT NULL", Boolean.class, "public." + table);
        return Boolean.TRUE.equals(b);
    }

    /** Exact count of one of this class's own constant table names; null when the table is absent. */
    private Long count(String table) {
        if (!exists(table)) return null;
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }

    private Long sum(List<String> tables) {
        Long total = null;
        for (String t : tables) {
            Long n = count(t);
            if (n != null) total = (total == null ? 0 : total) + n;
        }
        return total;
    }

    private static long num(Object o) {
        if (o instanceof Number n) return n.longValue();
        try { return o == null ? 0 : Long.parseLong(o.toString()); } catch (Exception e) { return 0; }
    }

    static String human(Long bytes) {
        if (bytes == null) return null;
        double b = bytes;
        String[] u = {"B", "KB", "MB", "GB", "TB"};
        int i = 0;
        while (b >= 1024 && i < u.length - 1) { b /= 1024; i++; }
        return String.format(Locale.ROOT, i == 0 ? "%.0f %s" : "%.1f %s", b, u[i]);
    }
}
