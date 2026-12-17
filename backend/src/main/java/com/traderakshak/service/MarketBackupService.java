package com.traderakshak.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.config.AppProperties;
import com.traderakshak.entity.User;
import com.traderakshak.exception.TradeRakshakException;
import com.traderakshak.security.LocalKeys;
import com.traderakshak.service.support.NotificationCenterService;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSetMetaData;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Market-data backup, restore and archive-and-clear (design v5 section 9).
 *
 * <ul>
 *   <li>Backup: one table, a date range and optional symbol / segment / timeframe, written to an encrypted file
 *       with a manifest (rows, date range, SHA-256), then read back to prove it: VERIFIED only when the tag,
 *       the checksum and the row count all match.</li>
 *   <li>Restore: from a verified backup, merge (rows already there are kept) or replace (the scope is emptied
 *       first, in the same transaction). The dry run gives the counts; a second person approves.</li>
 *   <li>Archive and clear: after a second person approves, a fresh backup is taken and verified, and only then
 *       are the same rows deleted, in one transaction that also checks the count it deletes.</li>
 * </ul>
 * Jobs run one at a time on their own thread, so a large backup never holds a web request.
 */
@Slf4j
@Service
public class MarketBackupService {

    /** The tables a backup may cover, and the date column that scopes them. Names never come from the request. */
    record Target(String table, String dateColumn, boolean dateTyped, boolean candles, String label) {}

    static final Map<String, Target> TARGETS = new LinkedHashMap<>();
    static {
        add(new Target("broker_market_candles", "trade_date", false, true, "Stock and F&O candles"));
        add(new Target("broker_index_candles", "trade_date", false, true, "Index candles (live)"));
        add(new Target("index_data", "trade_date", false, false, "Index closes (NSE)"));
        add(new Target("institutional_activity", "trade_date", true, false, "FII / DII activity"));
        add(new Target("market_health_history", "trade_date", false, false, "Market health history"));
        add(new Target("sector_snapshot", "trade_date", true, false, "Sector snapshots"));
    }
    private static void add(Target t) { TARGETS.put(t.table(), t); }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int BATCH = 1000;

    private final JdbcTemplate jdbc;
    private final JdbcTemplate streaming;
    private final TransactionTemplate tx;
    private final AuditLog audit;
    private final LocalKeys keys;
    private final Path dir;
    private final NotificationCenterService notices;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "market-backup");
        t.setDaemon(true);
        return t;
    });

    public MarketBackupService(JdbcTemplate jdbc, PlatformTransactionManager txm, AuditLog audit, LocalKeys keys, AppProperties props,
                               @Lazy NotificationCenterService notices) {
        this.jdbc = jdbc;
        this.streaming = new JdbcTemplate(Objects.requireNonNull(jdbc.getDataSource()));
        this.streaming.setFetchSize(5000);        // a cursor, so millions of rows are never in memory together
        this.tx = new TransactionTemplate(txm);
        this.audit = audit;
        this.keys = keys;
        this.notices = notices;
        this.dir = Path.of(props.getStorage().getBackupDir(), "market-data").toAbsolutePath().normalize();
    }

    @PreDestroy
    void stop() { worker.shutdownNow(); }

    /** For tests: waits until queued jobs have finished. */
    public boolean drain(long seconds) throws InterruptedException {
        var done = worker.submit(() -> {});
        try { done.get(seconds, TimeUnit.SECONDS); return true; } catch (Exception e) { return false; }
    }

    // ── Scope ──────────────────────────────────────────────────────────────────

    /** A checked scope: a known table, an ISO date range of at most ten years, and optional filters for candles. */
    record Scope(Target target, LocalDate from, LocalDate to, String symbol, String segment, String timeframe) {
        Map<String, Object> json() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("from", from.toString()); m.put("to", to.toString());
            if (symbol != null) m.put("symbol", symbol);
            if (segment != null) m.put("segment", segment);
            if (timeframe != null) m.put("timeframe", timeframe);
            return m;
        }

        /** The WHERE clause (fixed text) and its parameters. */
        Object[] where(List<Object> params) {
            StringBuilder w = new StringBuilder();
            String col = "\"" + target.dateColumn() + "\"";
            if (target.dateTyped()) { w.append(col).append(" BETWEEN ? AND ?"); params.add(from); params.add(to); }
            else { w.append(col).append(" BETWEEN ? AND ?"); params.add(from.toString()); params.add(to.toString()); }
            if (symbol != null) { w.append(" AND UPPER(COALESCE(symbol, '')) = ?"); params.add(symbol); }
            if (segment != null) { w.append(" AND UPPER(COALESCE(exchange_segment, '')) = ?"); params.add(segment); }
            if (timeframe != null) { w.append(" AND UPPER(COALESCE(candle_mode, '')) = ?"); params.add(timeframe); }
            return new Object[]{w.toString(), params.toArray()};
        }
    }

    static Scope scope(String table, Object from, Object to, Object symbol, Object segment, Object timeframe) {
        Target t = TARGETS.get(table == null ? "" : table.trim());
        if (t == null) throw new TradeRakshakException("BACKUP-001", "Choose one of the listed tables.");
        LocalDate f = date(from), e = date(to);
        if (f == null || e == null) throw new TradeRakshakException("BACKUP-002", "Give a from and to date (YYYY-MM-DD).");
        if (e.isBefore(f)) throw new TradeRakshakException("BACKUP-003", "The to date is before the from date.");
        if (f.plusYears(10).isBefore(e)) throw new TradeRakshakException("BACKUP-004", "Ten years at most in one backup.");
        String sym = word(symbol, "[A-Z0-9&._-]{1,40}"), seg = word(segment, "[A-Z0-9_]{1,20}"), tf = word(timeframe, "[A-Z0-9_]{1,20}");
        if (!t.candles() && (sym != null || seg != null || tf != null))
            throw new TradeRakshakException("BACKUP-005", "Symbol, segment and timeframe apply to the candle tables only.");
        return new Scope(t, f, e, sym, seg, tf);
    }

    private static LocalDate date(Object v) {
        try { return v == null || v.toString().isBlank() ? null : LocalDate.parse(v.toString().trim()); } catch (Exception e) { return null; }
    }

    private static String word(Object v, String pattern) {
        if (v == null || v.toString().isBlank()) return null;
        String s = v.toString().trim().toUpperCase(Locale.ROOT);
        if (!s.matches(pattern)) throw new TradeRakshakException("BACKUP-006", "That filter has characters it cannot have: " + s);
        return s;
    }

    public long count(Scope s) {
        List<Object> p = new ArrayList<>();
        Object[] w = s.where(p);
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM \"" + s.target().table() + "\" WHERE " + w[0], Long.class, (Object[]) w[1]);
        return n == null ? 0 : n;
    }

    // ── Catalogue ──────────────────────────────────────────────────────────────

    public Map<String, Object> overview() {
        List<Map<String, Object>> targets = new ArrayList<>();
        TARGETS.values().forEach(t -> targets.add(Map.of("table", t.table(), "label", t.label(), "candles", t.candles())));
        List<Map<String, Object>> sets = jdbc.queryForList("SELECT b.id, b.target, b.scope::text AS scope, b.file_name, b.rows, b.bytes, b.sha256, b.status, "
            + "b.error, b.reason, b.request_id, b.created_at, b.verified_at, b.cleared_at, u.name AS created_by_name "
            + "FROM backup_set b LEFT JOIN users u ON u.id = b.created_by ORDER BY b.id DESC LIMIT 100").stream().map(r -> {
                Map<String, Object> m = new LinkedHashMap<>(r);
                m.put("scope", parse((String) r.get("scope")));
                return m;
            }).toList();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("targets", targets);
        out.put("backups", sets);
        out.put("folder", dir.toString());
        return out;
    }

    // ── Backup ─────────────────────────────────────────────────────────────────

    public Map<String, Object> preview(String table, Object from, Object to, Object symbol, Object segment, Object timeframe) {
        Scope s = scope(table, from, to, symbol, segment, timeframe);
        return Map.of("table", s.target().table(), "scope", s.json(), "rows", count(s));
    }

    /** Queues a backup and returns its catalogue id at once; the screen polls the catalogue. */
    public Map<String, Object> startBackup(User u, String table, Object from, Object to, Object symbol, Object segment, Object timeframe) {
        Scope s = scope(table, from, to, symbol, segment, timeframe);
        long id = newSet(u.getId(), s, "MANUAL", null);
        audit.record(u, "DATA_BACKUP_STARTED", "BACKUP_SET", id, s.target().table(), null, s.json());
        worker.submit(() -> runBackup(id, s, u.getId()));
        return Map.of("id", id, "rows", count(s));
    }

    /**
     * A backup started by the Data Warehouse schedule (DAILY, WEEKLY or MONTHLY) rather than by a person.
     * Same file, checksum and verification as a manual one; {@code ownerId} receives the result notice.
     */
    public long startScheduled(long ownerId, String table, LocalDate from, LocalDate to, String reason) {
        Scope s = scope(table, from.toString(), to.toString(), null, null, null);
        long id = newSet(ownerId, s, reason, null);
        audit.record(null, "DATA_BACKUP_SCHEDULED", "BACKUP_SET", id, s.target().label(), null, Map.of("schedule", reason, "scope", s.json()));
        worker.submit(() -> runBackup(id, s, ownerId));
        return id;
    }

    private long newSet(long userId, Scope s, String reason, Long requestId) {
        Long id = jdbc.queryForObject("INSERT INTO backup_set (target, scope, reason, request_id, created_by) VALUES (?, CAST(? AS JSONB), ?, ?, ?) RETURNING id",
            Long.class, s.target().table(), json(s.json()), reason, requestId, userId);
        return Objects.requireNonNull(id);
    }

    /** Writes and verifies one backup. Returns true when VERIFIED. Never throws. */
    boolean runBackup(long id, Scope s, long userId) {
        String name = s.target().table() + "-" + s.from() + "-" + s.to() + "-" + id + ".trb";
        Path file = dir.resolve(name);
        try {
            Files.createDirectories(dir);
            MarketBackupFile codec = new MarketBackupFile(keys.credentialKey());
            List<Object> p = new ArrayList<>();
            Object[] w = s.where(p);
            long rows;
            try (MarketBackupFile.Writer out = codec.write(file)) {
                boolean[] first = {true};
                // A cursor needs a transaction; read-only, so it holds no locks that block writers.
                tx.executeWithoutResult(st -> streaming.query("SELECT * FROM \"" + s.target().table() + "\" WHERE " + w[0] + " ORDER BY 1",
                    (RowCallbackHandler) rs -> {
                        try {
                            ResultSetMetaData md = rs.getMetaData();
                            int n = md.getColumnCount();
                            if (first[0]) {
                                List<String> cols = new ArrayList<>(n);
                                for (int i = 1; i <= n; i++) cols.add(md.getColumnName(i));
                                out.header(cols);
                                first[0] = false;
                            }
                            List<String> v = new ArrayList<>(n);
                            for (int i = 1; i <= n; i++) v.add(rs.getString(i));
                            out.row(v);
                        } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
                    }, (Object[]) w[1]));
                if (first[0]) out.header(columns(s.target().table()));
                out.close();
                rows = out.rows();
                jdbc.update("UPDATE backup_set SET file_name = ?, rows = ?, sha256 = ?, bytes = ? WHERE id = ?", name, rows, out.sha256(), Files.size(file), id);
                writeManifest(file, id, s, rows, out.sha256());
            }
            String problem = verify(id);
            if (problem != null) throw new IllegalStateException(problem);
            notices.notify(userId, "DATA_BACKUP_VERIFIED", "Backup verified: " + s.target().label(),
                rows + " rows, " + s.from() + " to " + s.to() + ". The file was read back and its checksum matches.", "/admin/data-hub", "backup:" + id);
            return true;
        } catch (Throwable e) {
            String why = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            log.warn("[Backup] #{} {} failed: {}", id, s.target().table(), why);
            jdbc.update("UPDATE backup_set SET status = 'FAILED', error = ? WHERE id = ?", cut(why, 1000), id);
            notices.notify(userId, "DATA_BACKUP_FAILED", "Backup failed: " + s.target().label(), cut(why, 300), "/admin/data-hub", "backup:" + id);
            return false;
        }
    }

    private List<String> columns(String table) {
        return jdbc.queryForList("SELECT column_name FROM information_schema.columns WHERE table_schema = current_schema() AND table_name = ? ORDER BY ordinal_position",
            String.class, table);
    }

    private void writeManifest(Path file, long id, Scope s, long rows, String sha) throws Exception {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("backup_id", id);
        m.put("table", s.target().table());
        m.put("scope", s.json());
        m.put("rows", rows);
        m.put("sha256", sha);
        m.put("format", "TRB1: gzip CSV, AES-256-CTR, HMAC-SHA-256; key from this installation's credential key");
        m.put("written_at", java.time.OffsetDateTime.now().toString());
        Files.writeString(file.resolveSibling(file.getFileName() + ".manifest.json"), JSON.writerWithDefaultPrettyPrinter().writeValueAsString(m));
    }

    /** Reads the file back: tag, checksum and row count. Marks VERIFIED or returns what is wrong. */
    public String verify(long id) throws Exception {
        Map<String, Object> b = set(id);
        Path file = fileOf(b);
        if (file == null || !Files.exists(file)) return "The backup file is missing.";
        MarketBackupFile codec = new MarketBackupFile(keys.credentialKey());
        MarketBackupFile.Check c = codec.check(file);
        if (!c.authentic()) return "The file does not match this installation's key or was changed after it was written.";
        if (!Objects.equals(c.sha256(), b.get("sha256"))) return "The checksum does not match the catalogue.";
        long n = codec.read(file, (cols, v) -> {});
        long want = ((Number) b.get("rows")).longValue();
        if (n != want) return "The file holds " + n + " rows; the catalogue says " + want + ".";
        jdbc.update("UPDATE backup_set SET status = 'VERIFIED', verified_at = now(), error = NULL WHERE id = ?", id);
        return null;
    }

    private Map<String, Object> set(long id) {
        return jdbc.queryForList("SELECT id, target, scope::text AS scope, file_name, rows, sha256, status, cleared_at FROM backup_set WHERE id = ?", id)
            .stream().findFirst().orElseThrow(() -> new TradeRakshakException("BACKUP-404", "No such backup."));
    }

    private Path fileOf(Map<String, Object> b) {
        Object name = b.get("file_name");
        if (name == null || !name.toString().matches("[A-Za-z0-9_.-]+\\.trb")) return null;
        Path p = dir.resolve(name.toString()).normalize();
        return p.startsWith(dir) ? p : null;
    }

    private Scope scopeOf(Map<String, Object> b) {
        Map<String, Object> s = parse((String) b.get("scope"));
        return scope((String) b.get("target"), s.get("from"), s.get("to"), s.get("symbol"), s.get("segment"), s.get("timeframe"));
    }

    // ── Restore ────────────────────────────────────────────────────────────────

    /** The counts a restore request shows before anyone approves it. */
    public Map<String, Object> restoreDryRun(long backupId, String mode) {
        Map<String, Object> b = set(backupId);
        if (!"VERIFIED".equals(b.get("status"))) throw new TradeRakshakException("BACKUP-010", "Only a verified backup can be restored.");
        String m = mode(mode);
        Scope s = scopeOf(b);
        long now = count(s), inFile = ((Number) b.get("rows")).longValue();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("backup_id", backupId);
        out.put("table", s.target().table());
        out.put("mode", m);
        out.put("scope", s.json());
        out.put("rows_in_backup", inFile);
        out.put("rows_in_database_now", now);
        out.put("will_delete_first", "REPLACE".equals(m) ? now : 0);
        out.put("note", "REPLACE".equals(m)
            ? "The scope is emptied and the backup written back, in one transaction: if anything fails, nothing changes."
            : "Rows already in the database (same key) are kept; only missing rows are added.");
        return out;
    }

    static String mode(String mode) {
        String m = mode == null ? "" : mode.trim().toUpperCase(Locale.ROOT);
        if (!m.equals("MERGE") && !m.equals("REPLACE")) throw new TradeRakshakException("BACKUP-011", "Choose merge or replace.");
        return m;
    }

    /** Runs an approved restore. Returns a one-line result; throws when it failed (nothing was changed). */
    String runRestore(long backupId, String mode) throws Exception {
        Map<String, Object> b = set(backupId);
        String problem = verify(backupId);
        if (problem != null) throw new IllegalStateException(problem);
        Scope s = scopeOf(b);
        Path file = fileOf(b);
        String table = s.target().table();
        Map<String, String> types = new LinkedHashMap<>();
        jdbc.query("SELECT a.attname, format_type(a.atttypid, a.atttypmod) FROM pg_attribute a WHERE a.attrelid = CAST(? AS regclass) AND a.attnum > 0 AND NOT a.attisdropped",
            rs -> { types.put(rs.getString(1), rs.getString(2)); }, table);
        MarketBackupFile codec = new MarketBackupFile(keys.credentialKey());
        long[] done = new long[2];   // deleted, inserted
        tx.executeWithoutResult(st -> {
            try {
                if ("REPLACE".equals(mode)) {
                    List<Object> p = new ArrayList<>();
                    Object[] w = s.where(p);
                    done[0] = jdbc.update("DELETE FROM \"" + table + "\" WHERE " + w[0], (Object[]) w[1]);
                }
                String[] sql = {null};
                List<Object[]> batch = new ArrayList<>(BATCH);
                codec.read(file, (cols, v) -> {
                    if (sql[0] == null) sql[0] = insertSql(table, cols, types);
                    batch.add(v.toArray());
                    if (batch.size() >= BATCH) { done[1] += sum(jdbc.batchUpdate(sql[0], batch)); batch.clear(); }
                });
                if (!batch.isEmpty()) done[1] += sum(jdbc.batchUpdate(sql[0], batch));
            } catch (RuntimeException e) { throw e; }
            catch (Exception e) { throw new IllegalStateException(e.getMessage(), e); }
        });
        return ("REPLACE".equals(mode) ? done[0] + " deleted, " : "") + done[1] + " restored"
            + ("MERGE".equals(mode) ? ", " + (((Number) b.get("rows")).longValue() - done[1]) + " already there" : "");
    }

    /** Column names come from the backup's header but must be real columns of the table; values are parameters. */
    static String insertSql(String table, List<String> cols, Map<String, String> types) {
        StringBuilder names = new StringBuilder(), vals = new StringBuilder();
        for (String c : cols) {
            String type = types.get(c);
            if (type == null || !c.matches("[a-z_][a-z0-9_]*")) throw new IllegalStateException("The backup has a column the table does not: " + c);
            if (names.length() > 0) { names.append(", "); vals.append(", "); }
            names.append('"').append(c).append('"');
            vals.append("CAST(? AS ").append(type).append(')');
        }
        return "INSERT INTO \"" + table + "\" (" + names + ") VALUES (" + vals + ") ON CONFLICT DO NOTHING";
    }

    private static long sum(int[] counts) { long n = 0; for (int c : counts) n += Math.max(c, 0); return n; }

    // ── Archive and clear ──────────────────────────────────────────────────────

    /** Takes and verifies a fresh backup of the scope, then deletes exactly those rows. Returns the result line. */
    String runArchiveClear(long requestId, long userId, Scope s) throws Exception {
        long before = count(s);
        long id = newSet(userId, s, "ARCHIVE", requestId);
        if (!runBackup(id, s, userId)) throw new IllegalStateException("The backup did not verify, so nothing was deleted (backup #" + id + ").");
        long rows = ((Number) set(id).get("rows")).longValue();
        Long deleted = tx.execute(st -> {
            List<Object> p = new ArrayList<>();
            Object[] w = s.where(p);
            int n = jdbc.update("DELETE FROM \"" + s.target().table() + "\" WHERE " + w[0], (Object[]) w[1]);
            // Rows written after the backup was read would be lost without a copy: then delete nothing.
            if (n != rows) { st.setRollbackOnly(); return -1L; }
            return (long) n;
        });
        if (deleted == null || deleted < 0)
            throw new IllegalStateException("Rows changed while the backup ran (" + before + " then " + rows + " in the backup); nothing was deleted. Ask again.");
        jdbc.update("UPDATE backup_set SET cleared_at = now() WHERE id = ?", id);
        return deleted + " rows archived to backup #" + id + " and cleared";
    }

    // ── Requests (data_hub_request) ────────────────────────────────────────────

    public Map<String, Object> requestRestore(User u, long backupId, String mode, String reason) {
        Map<String, Object> dry = restoreDryRun(backupId, mode);
        Map<String, Object> b = set(backupId);
        Long id = jdbc.queryForObject("INSERT INTO data_hub_request (action, target, params, preview, reason, requested_by) "
                + "VALUES ('RESTORE', ?, CAST(? AS JSONB), CAST(? AS JSONB), ?, ?) RETURNING id", Long.class,
            b.get("target"), json(Map.of("backup_id", backupId, "mode", dry.get("mode"))), json(dry), need(reason), u.getId());
        audit.record(u, "DATA_RESTORE_REQUESTED", "DATA_REQUEST", id, (String) b.get("target"), null, dry);
        return Map.of("id", Objects.requireNonNull(id), "dry_run", dry);
    }

    public Map<String, Object> requestArchiveClear(User u, String table, Object from, Object to, Object symbol, Object segment, Object timeframe, String reason) {
        Scope s = scope(table, from, to, symbol, segment, timeframe);
        long n = count(s);
        if (n == 0) throw new TradeRakshakException("BACKUP-020", "Nothing in that range to archive.");
        Long id = jdbc.queryForObject("INSERT INTO data_hub_request (action, target, params, preview, reason, requested_by) "
                + "VALUES ('ARCHIVE_CLEAR', ?, CAST(? AS JSONB), CAST(? AS JSONB), ?, ?) RETURNING id", Long.class,
            s.target().table(), json(s.json()), json(Map.of("rows", n)), need(reason), u.getId());
        audit.record(u, "DATA_ARCHIVE_REQUESTED", "DATA_REQUEST", id, s.target().table(), null, Map.of("rows", n, "scope", s.json()));
        return Map.of("id", Objects.requireNonNull(id), "rows", n);
    }

    /**
     * An approved RESTORE or ARCHIVE_CLEAR request: marks it APPROVED and queues the work, which sets DONE or FAILED.
     * DataHubService has already checked the approver is a second person and the request was pending.
     */
    public Map<String, Object> approve(User approver, long requestId, String action, String target, Map<String, Object> params, long requestedBy) {
        jdbc.update("UPDATE data_hub_request SET status = 'APPROVED', decided_by = ?, decided_at = now() WHERE id = ?", approver.getId(), requestId);
        worker.submit(() -> {
            try {
                String result;
                if ("RESTORE".equals(action)) {
                    long backup = Long.parseLong(String.valueOf(params.get("backup_id")));
                    result = runRestore(backup, mode(String.valueOf(params.get("mode"))));
                } else {
                    result = runArchiveClear(requestId, approver.getId(), scope(target, params.get("from"), params.get("to"),
                        params.get("symbol"), params.get("segment"), params.get("timeframe")));
                }
                jdbc.update("UPDATE data_hub_request SET status = 'DONE', result = ? WHERE id = ?", cut(result, 500), requestId);
                audit.record(approver, "RESTORE".equals(action) ? "DATA_RESTORE_DONE" : "DATA_ARCHIVE_DONE", "DATA_REQUEST", requestId, target, null, Map.of("result", result));
                notices.notify(List.of(requestedBy, approver.getId()), "DATA_REQUEST_DONE", humanAction(action) + " finished", result, "/admin/data-hub", "request:" + requestId + ":done");
            } catch (Throwable e) {
                String why = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                log.warn("[Backup] request #{} {} failed: {}", requestId, action, why);
                jdbc.update("UPDATE data_hub_request SET status = 'FAILED', result = ? WHERE id = ?", cut(why, 500), requestId);
                notices.notify(List.of(requestedBy, approver.getId()), "DATA_REQUEST_FAILED", humanAction(action) + " failed", cut(why, 300), "/admin/data-hub", "request:" + requestId + ":failed");
            }
        });
        audit.record(approver, "DATA_REQUEST_APPROVED", "DATA_REQUEST", requestId, target, null, Map.of("action", action));
        return Map.of("id", requestId, "status", "APPROVED");
    }

    private static String humanAction(String action) { return "RESTORE".equals(action) ? "Restore" : "Archive and clear"; }

    /** The plain CSV (gzip) of a verified backup, for download. Checked first, so a changed file is never served. */
    public byte[] plainGzip(User u, long id) throws Exception {
        Map<String, Object> b = set(id);
        String problem = verify(id);
        if (problem != null) throw new TradeRakshakException("BACKUP-030", problem);
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        long rows = ((Number) b.get("rows")).longValue();
        if (rows > 500_000) throw new TradeRakshakException("BACKUP-031", "Over 500,000 rows: copy the file from the server folder instead.");
        try (var out = new java.io.PrintWriter(new java.io.OutputStreamWriter(new java.util.zip.GZIPOutputStream(buf), java.nio.charset.StandardCharsets.UTF_8))) {
            boolean[] head = {true};
            new MarketBackupFile(keys.credentialKey()).read(fileOf(b), (cols, v) -> {
                if (head[0]) { out.println(String.join(",", cols)); head[0] = false; }
                StringBuilder line = new StringBuilder();
                for (int i = 0; i < v.size(); i++) {
                    if (i > 0) line.append(',');
                    if (v.get(i) != null) line.append('"').append(v.get(i).replace("\"", "\"\"")).append('"');
                }
                out.println(line);
            });
        }
        audit.record(u, "DATA_BACKUP_DOWNLOADED", "BACKUP_SET", id, (String) b.get("target"), null, Map.of("rows", rows));
        return buf.toByteArray();
    }

    // ── Helpers ────────────────────────────────────────────────────────────────

    private static String need(String reason) {
        if (reason == null || reason.isBlank()) throw new TradeRakshakException("BACKUP-021", "Give a reason; the approver sees it.");
        return cut(reason.trim(), 500);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> parse(String json) {
        try { return json == null ? Map.of() : JSON.readValue(json, Map.class); } catch (Exception e) { return Map.of(); }
    }

    private static String json(Object o) {
        try { return JSON.writeValueAsString(o); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private static String cut(String s, int n) { return s == null ? null : s.length() <= n ? s : s.substring(0, n); }
}
