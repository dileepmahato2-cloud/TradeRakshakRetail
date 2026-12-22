package com.traderakshak.service.mcap;

import com.traderakshak.service.AppConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.*;
import java.sql.Date;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * How NSE's files get in: fetched from NSE's public archive, uploaded on the Backfill tab, or placed in the
 * drop folder. All three end in {@link McapService#process}.
 *
 * <p>Fetching asks for one file at a time with an ordinary request and a plain, honest user agent. When NSE
 * refuses (it often answers 403 to programs), the day stays Missing with the reason, and the file can be
 * uploaded or dropped instead. No cookies are harvested and no browser is imitated.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class McapIntake {

    static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    static final String PR_URL = "https://nsearchives.nseindia.com/archives/equities/bhavcopy/pr/";
    static final String BHAV_URL = "https://nsearchives.nseindia.com/products/content/";
    static final long PAUSE_MS = 2_000L;

    private final McapService mcap;
    private final JdbcTemplate jdbc;
    private final AppConfigService config;

    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "mcap-backfill");
        t.setDaemon(true);
        return t;
    });
    /** Today's automatic attempts per segment, for the retry limit. */
    private final Map<String, List<Instant>> attempts = new ConcurrentHashMap<>();
    /** Past days already tried automatically since start-up (each is tried once; the Backfill tab can retry). */
    private final Set<String> gapTried = ConcurrentHashMap.newKeySet();

    // ---------------------------------------------------------------- files from a person or the drop folder

    public record NamedFile(String name, byte[] bytes) {}

    public record FileOutcome(String file, String tradeDate, String result, String message, Long runId) {
        FileOutcome(String file, LocalDate d, String result, String message, Long runId) {
            this(file, d == null ? null : d.toString(), result, message, runId);
        }
    }

    /**
     * Reads any mix of PRddmmyy.zip, MCAPddmmyyyy.csv and sec_bhavdata_full_ddmmyyyy.csv, groups them by
     * trade date and processes each day once, oldest first.
     */
    public List<FileOutcome> ingest(String segmentCode, List<NamedFile> files, String via, Long userId) {
        mcap.requireActive(segmentCode, false);
        List<FileOutcome> out = new ArrayList<>();
        Map<LocalDate, byte[]> mcapByDay = new TreeMap<>();
        Map<LocalDate, byte[]> bhavByDay = new HashMap<>();
        Map<LocalDate, List<Long>> fileIdsByDay = new HashMap<>();
        Map<LocalDate, List<String>> namesByDay = new HashMap<>();

        for (NamedFile f : files) {
            McapFiles.Kind kind = McapFiles.kindOf(f.name());
            try {
                LocalDate named = McapFiles.dateFromName(f.name());
                byte[] mcapCsv = null, bhavCsv = null;
                LocalDate date;
                switch (kind) {
                    case PR_ZIP -> { mcapCsv = McapFiles.mcapFromPrZip(f.bytes()); date = McapFiles.parseMcap(mcapCsv, null).tradeDate();
                                     byte[] pd = McapFiles.pricesFromPrZip(f.bytes());
                                     if (pd != null) bhavByDay.putIfAbsent(date, pd); }
                    case MCAP_CSV -> { mcapCsv = f.bytes(); date = McapFiles.parseMcap(mcapCsv, null).tradeDate(); }
                    case BHAV_CSV -> { bhavCsv = f.bytes(); date = McapFiles.parseBhav(bhavCsv, null).tradeDate(); }
                    default -> throw new McapFiles.FileError("E102",
                        "Not an NSE file this reads. Use PRddmmyy.zip, MCAPddmmyyyy.csv or sec_bhavdata_full_ddmmyyyy.csv.");
                }
                if (named != null && !named.equals(date))
                    throw new McapFiles.FileError("E101", "The file name says " + named + " but the file is for " + date + ".");
                McapService.FileRow row = mcap.recordFile(segmentCode, kind.name(), f.name(), f.bytes(), date, via, userId);
                if (row.alreadyLoaded()) {
                    out.add(new FileOutcome(f.name(), date, "SKIPPED", row.message(), null));
                    continue;
                }
                fileIdsByDay.computeIfAbsent(date, k -> new ArrayList<>()).add(row.id());
                namesByDay.computeIfAbsent(date, k -> new ArrayList<>()).add(f.name());
                if (mcapCsv != null) mcapByDay.put(date, mcapCsv);
                if (bhavCsv != null) bhavByDay.put(date, bhavCsv);
            } catch (McapFiles.FileError e) {
                McapService.FileRow row = mcap.recordFile(segmentCode, kind.name(), f.name(), f.bytes(), null, via, userId);
                if (!row.alreadyLoaded()) mcap.markFile(row.id(), "REFUSED", e.code + ": " + e.getMessage(), null, null);
                out.add(new FileOutcome(f.name(), (LocalDate) null, "REFUSED", e.code + ": " + e.getMessage(), null));
            }
        }
        for (Map.Entry<LocalDate, List<Long>> e : fileIdsByDay.entrySet()) {
            LocalDate d = e.getKey();
            if (!mcapByDay.containsKey(d)) {
                for (Long id : e.getValue()) mcap.markFile(id, "FAILED", "Needs NSE's market-cap file (or PR zip) for the same day.", null, d);
                for (String n : namesByDay.get(d)) out.add(new FileOutcome(n, d, "FAILED", "Needs NSE's market-cap file (or PR zip) for " + d + ".", null));
            }
        }
        for (Map.Entry<LocalDate, byte[]> e : mcapByDay.entrySet()) {
            LocalDate d = e.getKey();
            McapService.Result r = mcap.process(segmentCode, d, e.getValue(), bhavByDay.get(d), false, userId);
            String status = "RELEASED".equals(r.status()) ? "LOADED" : "FAILED";
            for (Long id : fileIdsByDay.get(d)) mcap.markFile(id, status, r.message(), r.runId(), d);
            for (String n : namesByDay.get(d)) out.add(new FileOutcome(n, d, status, r.message(), r.runId()));
        }
        return out;
    }

    /** Files waiting in the drop folder for a segment, processed and moved to processed/ or rejected/. */
    public List<FileOutcome> scanDropFolder(String segmentCode, Long userId) {
        mcap.requireActive(segmentCode, false);
        Path dir = dropFolder(segmentCode);
        List<Path> paths = new ArrayList<>();
        try {
            Files.createDirectories(dir);
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
                for (Path p : ds) if (Files.isRegularFile(p)) paths.add(p);
            }
        } catch (IOException e) {
            throw new McapService.Refused("E100", "The drop folder " + dir + " cannot be read: " + e.getMessage());
        }
        if (paths.isEmpty()) return List.of();
        List<NamedFile> files = new ArrayList<>();
        for (Path p : paths) {
            try { files.add(new NamedFile(p.getFileName().toString(), Files.readAllBytes(p))); }
            catch (IOException e) { log.warn("drop folder file {} unreadable: {}", p, e.getMessage()); }
        }
        List<FileOutcome> out = ingest(segmentCode, files, "DROP_FOLDER", userId);
        for (FileOutcome o : out) {
            String sub = "LOADED".equals(o.result()) || "SKIPPED".equals(o.result()) ? "processed" : "rejected";
            try {
                Path target = dir.resolve(sub);
                Files.createDirectories(target);
                Files.move(dir.resolve(o.file()), target.resolve(o.file()), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                log.warn("could not move {} to {}: {}", o.file(), sub, e.getMessage());
            }
        }
        return out;
    }

    public Path dropFolder(String segmentCode) {
        Path base = Paths.get(config.getString("mcap.drop_folder", "mcap-drop"));
        if (!base.isAbsolute()) base = Paths.get(System.getProperty("user.dir")).resolve(base);
        return base.resolve(segmentCode.toUpperCase(Locale.ROOT)).normalize();
    }

    // ---------------------------------------------------------------- fetching from NSE

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20))
        .followRedirects(HttpClient.Redirect.NORMAL).build();

    /** Fetches and processes one day. Returns the outcome; never throws for a refused download. */
    public FileOutcome fetchDay(String segmentCode, LocalDate d, Long userId) {
        String pr = McapFiles.prName(d), bhav = McapFiles.bhavName(d);
        byte[] zip;
        try {
            zip = get(PR_URL + pr);
        } catch (IOException e) {
            return new FileOutcome(pr, d, "NOT_FETCHED", "E100: " + e.getMessage() + " Upload the file or put it in the drop folder.", null);
        }
        byte[] bhavBytes = null;
        try { bhavBytes = get(BHAV_URL + bhav); } catch (IOException e) { log.info("price file {} not fetched: {}", bhav, e.getMessage()); }
        List<NamedFile> files = new ArrayList<>();
        files.add(new NamedFile(pr, zip));
        if (bhavBytes != null) files.add(new NamedFile(bhav, bhavBytes));
        List<FileOutcome> out = ingest(segmentCode, files, "FETCH", userId);
        return out.stream().filter(o -> o.file().equals(pr)).findFirst().orElse(out.isEmpty() ? null : out.get(0));
    }

    byte[] get(String url) throws IOException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(60))
            .header("User-Agent", "TradeRakshak market-cap loader").GET().build();
        try {
            HttpResponse<byte[]> r = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
            if (r.statusCode() == 200 && r.body() != null && r.body().length > 0) return r.body();
            throw new IOException("NSE answered HTTP " + r.statusCode() + " for " + url.substring(url.lastIndexOf('/') + 1) + ".");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted.");
        }
    }

    // ---------------------------------------------------------------- backfill job, with Stop

    /** Starts fetching every trading day in the range that has no released day. One job per segment at a time. */
    public Map<String, Object> startBackfill(String segmentCode, LocalDate from, LocalDate to, Long userId) {
        mcap.requireActive(segmentCode, false);
        LocalDate today = LocalDate.now(IST);
        if (to.isAfter(today)) to = today;
        if (from.isAfter(to)) throw new McapService.Refused("E400", "The start date is after the end date.");
        if (from.isBefore(to.minusYears(1))) throw new McapService.Refused("E400", "Backfill at most one year at a time.");
        List<LocalDate> missing = missingDays(segmentCode, from, to);
        Long id;
        try {
            id = jdbc.queryForObject("INSERT INTO mcap_backfill_job (segment_code, from_date, to_date, status, days_total, started_by)"
                + " VALUES (?, ?, ?, 'RUNNING', ?, ?) RETURNING id", Long.class, segmentCode, Date.valueOf(from), Date.valueOf(to), missing.size(), userId);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new McapService.Refused("E405", "A backfill is already running for " + segmentCode + ". Stop it first.");
        }
        final long jobId = id;
        worker.submit(() -> runBackfill(jobId, segmentCode, missing, userId));
        return job(jobId);
    }

    private void runBackfill(long jobId, String seg, List<LocalDate> days, Long userId) {
        int done = 0, loaded = 0, failed = 0;
        String end = "DONE", msg = null;
        try {
            for (LocalDate d : days) {
                Boolean stop = jdbc.queryForObject("SELECT stop_requested FROM mcap_backfill_job WHERE id = ?", Boolean.class, jobId);
                if (Boolean.TRUE.equals(stop)) { end = "STOPPED"; msg = "Stopped after " + done + " of " + days.size() + " days. Days already stored are kept."; break; }
                jdbc.update("UPDATE mcap_backfill_job SET current_day = ? WHERE id = ?", Date.valueOf(d), jobId);
                FileOutcome o = fetchDay(seg, d, userId);
                if (o != null && "LOADED".equals(o.result())) loaded++; else failed++;
                done++;
                jdbc.update("UPDATE mcap_backfill_job SET days_done = ?, days_loaded = ?, days_failed = ?, message = ? WHERE id = ?",
                    done, loaded, failed, o == null ? null : d + ": " + o.message(), jobId);
                Thread.sleep(PAUSE_MS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            end = "STOPPED";
        } catch (RuntimeException e) {
            log.warn("market cap backfill {} failed", jobId, e);
            end = "FAILED";
            msg = "Stopped by an error: " + e.getMessage();
        }
        if (msg == null) msg = loaded + " of " + days.size() + " days loaded; " + failed + " not loaded (see Files received).";
        jdbc.update("UPDATE mcap_backfill_job SET status = ?, days_done = ?, days_loaded = ?, days_failed = ?, message = ?, current_day = NULL,"
            + " finished_at = now() WHERE id = ?", end, done, loaded, failed, msg, jobId);
    }

    public Map<String, Object> stopBackfill(String segmentCode) {
        List<Long> ids = jdbc.queryForList("SELECT id FROM mcap_backfill_job WHERE segment_code = ? AND status = 'RUNNING'", Long.class, segmentCode);
        if (ids.isEmpty()) throw new McapService.Refused("E404", "No backfill is running for " + segmentCode + ".");
        jdbc.update("UPDATE mcap_backfill_job SET stop_requested = TRUE WHERE id = ?", ids.get(0));
        return job(ids.get(0));
    }

    public Map<String, Object> job(long id) {
        return jdbc.queryForMap("SELECT id, segment_code, from_date, to_date, status, days_total, days_done, days_loaded, days_failed,"
            + " current_day, stop_requested, message, started_at, finished_at FROM mcap_backfill_job WHERE id = ?", id);
    }

    public List<LocalDate> missingDays(String seg, LocalDate from, LocalDate to) {
        Set<LocalDate> have = new HashSet<>(jdbc.queryForList("SELECT trade_date FROM mcap_run WHERE segment_code = ? AND status = 'RELEASED'"
            + " AND trade_date BETWEEN ? AND ?", LocalDate.class, seg, Date.valueOf(from), Date.valueOf(to)));
        List<LocalDate> out = new ArrayList<>();
        for (LocalDate d : mcap.tradingDays(from, to)) if (!have.contains(d)) out.add(d);
        return out;
    }

    /** A job left RUNNING by a restart can never finish; mark it so a new one can start. */
    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void closeOrphanJobs() {
        try {
            jdbc.update("UPDATE mcap_backfill_job SET status = 'STOPPED', message = 'Stopped by a restart of the application.',"
                + " finished_at = now() WHERE status = 'RUNNING'");
        } catch (Exception e) {
            log.debug("mcap_backfill_job not readable yet: {}", e.getMessage());
        }
    }

    // ---------------------------------------------------------------- the daily job

    /**
     * Every 15 minutes on weekday evenings. Each active segment is handled on its own: the drop folder first,
     * then (from the configured run time) today's file from NSE with the configured retries, then any of the
     * last ten trading days still missing, once each since start-up. A disabled segment is never touched.
     */
    @Scheduled(cron = "0 */15 18-23 * * MON-FRI", zone = "Asia/Kolkata")
    public void daily() {
        List<String> segments;
        try { segments = mcap.activeSegments(); } catch (Exception e) { log.debug("market cap tables not ready: {}", e.getMessage()); return; }
        for (String seg : segments) {
            try { dailyFor(seg); } catch (Exception e) { log.warn("market cap daily job for {} failed; other segments continue", seg, e); }
        }
    }

    void dailyFor(String seg) {
        scanDropFolder(seg, null);
        ZonedDateTime now = ZonedDateTime.now(IST);
        LocalDate today = now.toLocalDate();
        LocalTime runAt;
        try { runAt = LocalTime.parse(config.getString("mcap.run_time_ist", "19:30").trim(), DateTimeFormatter.ofPattern("H:mm")); }
        catch (Exception e) { runAt = LocalTime.of(19, 30); }
        boolean tradingDay = !mcap.tradingDays(today, today).isEmpty();
        if (tradingDay && !now.toLocalTime().isBefore(runAt) && missingDays(seg, today, today).size() == 1) {
            List<Instant> tries = attempts.computeIfAbsent(seg + today, k -> new ArrayList<>());
            int max = 1 + Math.max(0, config.getInt("mcap.retry_count", 3));
            long gapMin = Math.max(1, config.getInt("mcap.retry_minutes", 15));
            Instant last = tries.isEmpty() ? null : tries.get(tries.size() - 1);
            if (tries.size() < max && (last == null || Duration.between(last, Instant.now()).toMinutes() >= gapMin - 1)) {
                tries.add(Instant.now());
                FileOutcome o = fetchDay(seg, today, null);
                log.info("market cap {} {} attempt {}: {}", seg, today, tries.size(), o == null ? "-" : o.result() + " " + o.message());
            }
        }
        List<LocalDate> recent = mcap.tradingDays(today.minusDays(20), today.minusDays(1));
        if (recent.size() > 10) recent = recent.subList(recent.size() - 10, recent.size());
        if (recent.isEmpty()) return;
        for (LocalDate d : missingDays(seg, recent.get(0), recent.get(recent.size() - 1))) {
            if (gapTried.add(seg + d)) fetchDay(seg, d, null);
        }
    }
}
