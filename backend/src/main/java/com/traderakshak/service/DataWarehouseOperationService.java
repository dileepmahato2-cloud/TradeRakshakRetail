package com.traderakshak.service;

import jakarta.persistence.EntityManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The durable record of every Data Warehouse operation.
 *
 * <p>Operations used to live in a {@code ConcurrentHashMap} on {@code DataController}. That map
 * is lost on restart, which means an operation killed by a restart, a crash or a redeploy left
 * nothing behind to detect as interrupted and nothing to resume from - an operation that
 * vanishes looks exactly like one that never ran. Everything here exists so that the question
 * "what was running, and what is still left to do" can be answered from the database after the
 * process that was running it is gone.
 *
 * <p>This service does NOT fetch anything. It records what a fetcher is doing and decides what
 * remains. The fetchers ({@code DhanHistoricalBackfillService}, {@code DataFetchEngine},
 * {@code NseExchangeFetchService}) keep their own logic; they report progress here. Keeping the
 * bookkeeping separate from the fetching is what lets the recovery path be tested without a
 * broker connection, and what stops a change to one provider's quirks from touching the audit
 * trail.
 *
 * <p>It is also deliberately not a replacement for {@code dhan_historical_jobs} /
 * {@code dhan_backfill_batches}. Those have live rows that the backfill UI reads. A backfill is
 * recorded here as one kind of operation, linked by {@code source_job_id}.
 */
@Service
public class DataWarehouseOperationService {

    private static final Logger log = LoggerFactory.getLogger(DataWarehouseOperationService.class);

    /** Statuses that mean "this operation still owns its work". */
    public static final List<String> LIVE_STATUSES = List.of("QUEUED", "RUNNING");

    /**
     * The only checkpoint status that excludes a unit of work from a remaining-data fetch.
     *
     * <p>RUNNING is deliberately NOT in this set. A process that died while a chunk was RUNNING
     * did not finish that chunk, and treating it as done is precisely how a gap becomes
     * permanent and invisible.
     */
    public static final String CHECKPOINT_DONE = "DONE";

    private static final DateTimeFormatter CODE_STAMP =
        DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final EntityManager em;

    public DataWarehouseOperationService(EntityManager em) {
        this.em = em;
    }

    // ═════════════════════════════════════════════════════════════════════════════
    //  Starting an operation
    // ═════════════════════════════════════════════════════════════════════════════

    /**
     * Record a new operation, or return the one already running.
     *
     * <p>The specification requires that repeatedly clicking Start Fetching must not create a
     * second job. That is enforced here rather than in the UI, because a disabled button is not
     * a guarantee: a second browser tab, a double-submitted request or a scripted call all
     * bypass it. If this user already has a live operation for the same category and data type,
     * that operation is returned untouched and {@code reused} is true - the caller should show
     * the existing progress rather than start anything.
     *
     * @return the operation row, plus {@code reused} saying whether it was pre-existing.
     */
    @Transactional
    public Map<String, Object> startOrReuse(Long userId, Long institutionId, Map<String, Object> req) {
        String category = upper(str(req.get("dataCategory"), "TECHNICAL"));
        String dataType = upper(str(req.get("dataType"), "UNKNOWN"));

        Map<String, Object> existing = findLive(userId, category, dataType);
        if (existing != null) {
            existing.put("reused", true);
            return existing;
        }

        String code = nextOperationCode();
        em.createNativeQuery(
            "INSERT INTO dw_operation (operation_code, user_id, institution_id, exchange, segment,"
          + " data_category, data_type, operation_type, timeframe, provider, instrument_scope,"
          + " instrument_filter, from_date, to_date, status, total_expected, total_instruments,"
          + " message, started_at, last_progress_at, parent_operation_id, recovery_attempt,"
          + " source_job_id)"
          + " VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,'RUNNING',?15,?16,?17,"
          + " CURRENT_TIMESTAMP, CURRENT_TIMESTAMP,?18,?19,?20)")
            .setParameter(1, code)
            .setParameter(2, userId)
            .setParameter(3, institutionId)
            .setParameter(4, upper(str(req.get("exchange"), "NSE")))
            .setParameter(5, str(req.get("segment"), null))
            .setParameter(6, category)
            .setParameter(7, dataType)
            .setParameter(8, upper(str(req.get("operationType"), "FULL")))
            .setParameter(9, str(req.get("timeframe"), null))
            .setParameter(10, str(req.get("provider"), null))
            .setParameter(11, upper(str(req.get("instrumentScope"), "ALL")))
            .setParameter(12, str(req.get("instrumentFilter"), null))
            .setParameter(13, str(req.get("fromDate"), null))
            .setParameter(14, str(req.get("toDate"), null))
            // Null unless the caller genuinely knows the workload. A percentage derived from a
            // guess is a fabricated measurement, and the UI shows an indeterminate bar instead.
            .setParameter(15, longOrNull(req.get("totalExpected")))
            .setParameter(16, intOr(req.get("totalInstruments"), 0))
            .setParameter(17, str(req.get("message"), null))
            .setParameter(18, longOrNull(req.get("parentOperationId")))
            .setParameter(19, intOr(req.get("recoveryAttempt"), 0))
            .setParameter(20, longOrNull(req.get("sourceJobId")))
            .executeUpdate();

        Map<String, Object> created = byCode(code);
        if (created == null) {
            // Should be impossible, but never hand back a half-truth: the caller would go on to
            // report progress against an operation that does not exist.
            throw new IllegalStateException("Operation " + code + " was inserted but cannot be read back");
        }
        created.put("reused", false);
        log.info("[DW] Operation {} started: {} / {} ({})", code, category, dataType,
                 created.get("operation_type"));
        return created;
    }

    /** A live operation for this user and data type, or null. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> findLive(Long userId, String dataCategory, String dataType) {
        List<Object[]> rows = em.createNativeQuery(
            "SELECT " + COLUMNS + " FROM dw_operation"
          + " WHERE user_id = ?1 AND data_category = ?2 AND data_type = ?3"
          + "   AND status IN ('QUEUED','RUNNING') ORDER BY id DESC")
            .setParameter(1, userId)
            .setParameter(2, upper(dataCategory))
            .setParameter(3, upper(dataType))
            .setMaxResults(1)
            .getResultList();
        return rows.isEmpty() ? null : toMap(rows.get(0));
    }

    /**
     * A readable, unique operation code.
     *
     * <p>Second-resolution plus a per-second counter: two operations started in the same second
     * must not collide, and the unique index on operation_code would otherwise reject the
     * second one and fail a legitimate start.
     */
    private String nextOperationCode() {
        String stamp = LocalDateTime.now().format(CODE_STAMP);
        for (int suffix = 1; suffix <= 99; suffix++) {
            String candidate = "DW-" + stamp + "-" + String.format("%02d", suffix);
            Object n = em.createNativeQuery(
                "SELECT count(*) FROM dw_operation WHERE operation_code = ?1")
                .setParameter(1, candidate).getSingleResult();
            if (((Number) n).longValue() == 0) return candidate;
        }
        // 99 operations in one second is not a real workload; fall back rather than loop.
        return "DW-" + stamp + "-" + System.nanoTime() % 100000;
    }

    // ═════════════════════════════════════════════════════════════════════════════
    //  Checkpoints
    // ═════════════════════════════════════════════════════════════════════════════

    /**
     * Create the units of work for an operation, before any of them is attempted.
     *
     * <p>Seeding up front is what makes "remaining" answerable: without the full list, a
     * resume can only know what succeeded, never what was never reached. Each unit is inserted
     * as PENDING.
     *
     * <p>Safe to call again on the same operation - the unique index on the unit means a repeat
     * adds only units that were missing, so extending a scope cannot duplicate existing work.
     *
     * @return how many checkpoints were newly created.
     */
    @Transactional
    public int seedCheckpoints(long operationId, List<Map<String, Object>> units) {
        if (units == null || units.isEmpty()) return 0;
        int created = 0;
        for (Map<String, Object> u : units) {
            try {
                created += em.createNativeQuery(
                    "INSERT INTO dw_operation_checkpoint (operation_id, exchange, symbol, data_type,"
                  + " timeframe, chunk_index, chunk_label, from_date, to_date, status)"
                  + " VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,'PENDING')"
                  // Targetless DO NOTHING, which covers ANY unique violation including the
                  // expression index on the unit. This is what makes seeding idempotent: a
                  // re-seed adds only the units that were missing, so a scope can be widened
                  // without duplicating - or re-fetching - work already recorded.
                  + " ON CONFLICT DO NOTHING")
                    .setParameter(1, operationId)
                    .setParameter(2, upper(str(u.get("exchange"), "NSE")))
                    .setParameter(3, upper(str(u.get("symbol"), "")))
                    .setParameter(4, upper(str(u.get("dataType"), "UNKNOWN")))
                    .setParameter(5, str(u.get("timeframe"), null))
                    .setParameter(6, intOrNull(u.get("chunkIndex")))
                    .setParameter(7, str(u.get("chunkLabel"), null))
                    .setParameter(8, str(u.get("fromDate"), null))
                    .setParameter(9, str(u.get("toDate"), null))
                    .executeUpdate();
            } catch (Exception e) {
                // One malformed unit must not abandon the rest of the scope, but it must be
                // visible rather than swallowed.
                log.warn("[DW] Could not seed checkpoint for {} on operation {}: {}",
                         u.get("symbol"), operationId, e.getMessage());
            }
        }
        recountInstruments(operationId);
        return created;
    }

    /** Mark a unit as started. Written before the work, so a kill leaves it not-done. */
    @Transactional
    public void checkpointRunning(long operationId, String symbol, String dataType,
                                  String timeframe, Integer chunkIndex) {
        em.createNativeQuery(
            "UPDATE dw_operation_checkpoint SET status='RUNNING', attempt_count = attempt_count + 1,"
          + " started_at = COALESCE(started_at, CURRENT_TIMESTAMP), updated_at = CURRENT_TIMESTAMP"
          + " WHERE " + UNIT_MATCH)
            .setParameter(1, operationId).setParameter(2, upper(symbol))
            .setParameter(3, upper(dataType)).setParameter(4, timeframe)
            .setParameter(5, chunkIndex)
            .executeUpdate();
    }

    /**
     * Record the outcome of a unit of work.
     *
     * @param status DONE, FAILED or SKIPPED. Only DONE excludes the unit from a later
     *               remaining-data fetch.
     */
    @Transactional
    public void checkpointFinished(long operationId, String symbol, String dataType,
                                   String timeframe, Integer chunkIndex, String status,
                                   long fetched, long saved, long duplicate, long invalid,
                                   long failed, String errorCode, String error) {
        String s = upper(status);
        em.createNativeQuery(
            "UPDATE dw_operation_checkpoint SET status = ?6,"
          + " records_fetched = ?7, records_saved = ?8, records_duplicate = ?9,"
          + " records_invalid = ?10, records_failed = ?11,"
          + " last_error_code = ?12, last_error = ?13,"
          + " completed_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP"
          + " WHERE " + UNIT_MATCH)
            .setParameter(1, operationId).setParameter(2, upper(symbol))
            .setParameter(3, upper(dataType)).setParameter(4, timeframe)
            .setParameter(5, chunkIndex)
            .setParameter(6, s)
            .setParameter(7, fetched).setParameter(8, saved).setParameter(9, duplicate)
            .setParameter(10, invalid).setParameter(11, failed)
            .setParameter(12, errorCode).setParameter(13, error)
            .executeUpdate();
        rollUp(operationId);
    }

    /** Units of this operation that are not DONE - exactly what a resume must process. */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> remainingCheckpoints(long operationId, int limit) {
        List<Object[]> rows = em.createNativeQuery(
            "SELECT id, exchange, symbol, data_type, timeframe, chunk_index, chunk_label,"
          + " from_date, to_date, status, attempt_count, last_error_code, last_error"
          + " FROM dw_operation_checkpoint"
          + " WHERE operation_id = ?1 AND status <> '" + CHECKPOINT_DONE + "'"
          + " ORDER BY symbol, COALESCE(chunk_index, 0)")
            .setParameter(1, operationId)
            .setMaxResults(limit <= 0 ? 5000 : limit)
            .getResultList();
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Object[] r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("checkpoint_id", r[0]); m.put("exchange", r[1]); m.put("symbol", r[2]);
            m.put("data_type", r[3]);     m.put("timeframe", r[4]); m.put("chunk_index", r[5]);
            m.put("chunk_label", r[6]);   m.put("from_date", r[7]); m.put("to_date", r[8]);
            m.put("status", r[9]);        m.put("attempt_count", r[10]);
            m.put("last_error_code", r[11]); m.put("last_error", r[12]);
            out.add(m);
        }
        return out;
    }

    /** Counts by checkpoint status, which is what the recovery popup reports. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> checkpointSummary(long operationId) {
        List<Object[]> rows = em.createNativeQuery(
            "SELECT status, count(*), COALESCE(sum(records_saved),0), COALESCE(sum(records_failed),0)"
          + " FROM dw_operation_checkpoint WHERE operation_id = ?1 GROUP BY status")
            .setParameter(1, operationId).getResultList();
        Map<String, Object> out = new LinkedHashMap<>();
        long total = 0, done = 0, pending = 0, failedUnits = 0, running = 0, skipped = 0, saved = 0;
        for (Object[] r : rows) {
            String st = String.valueOf(r[0]);
            long n = ((Number) r[1]).longValue();
            total += n;
            saved += ((Number) r[2]).longValue();
            switch (st) {
                case "DONE"    -> done += n;
                case "PENDING" -> pending += n;
                case "RUNNING" -> running += n;
                case "FAILED"  -> failedUnits += n;
                case "SKIPPED" -> skipped += n;
                default        -> { }
            }
        }
        out.put("total_units", total);
        out.put("completed_units", done);
        out.put("pending_units", pending);
        // A unit left RUNNING by a dead process is pending work, and is counted as remaining.
        out.put("running_units", running);
        out.put("failed_units", failedUnits);
        out.put("skipped_units", skipped);
        out.put("remaining_units", total - done);
        out.put("records_saved", saved);
        return out;
    }

    // ═════════════════════════════════════════════════════════════════════════════
    //  Progress, completion, interruption
    // ═════════════════════════════════════════════════════════════════════════════

    /** Heartbeat plus the symbol in flight. {@code last_progress_at} is how staleness is seen. */
    @Transactional
    public void touch(long operationId, String currentSymbol, String message) {
        em.createNativeQuery(
            "UPDATE dw_operation SET current_symbol = COALESCE(?2, current_symbol),"
          + " message = COALESCE(?3, message),"
          + " last_progress_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP"
          + " WHERE id = ?1")
            .setParameter(1, operationId)
            .setParameter(2, currentSymbol)
            .setParameter(3, message)
            .executeUpdate();
    }

    /**
     * Recompute the operation's totals from its checkpoints.
     *
     * <p>Derived rather than incremented. An incremented counter drifts the moment a retry
     * re-processes a unit, and then the header disagrees with the table underneath it; summing
     * the checkpoints cannot drift because the checkpoints are the record.
     */
    @Transactional
    public void rollUp(long operationId) {
        em.createNativeQuery(
            "UPDATE dw_operation o SET"
          + "   processed_instruments = s.done_units,"
          + "   successful_instruments = s.done_units,"
          + "   failed_instruments = s.failed_units,"
          + "   skipped_instruments = s.skipped_units,"
          + "   records_fetched = s.fetched, records_saved = s.saved,"
          + "   records_duplicate = s.dup, records_invalid = s.inval, records_failed = s.failed,"
          + "   last_progress_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP"
          + " FROM ("
          + "   SELECT operation_id,"
          + "     count(*) FILTER (WHERE status = 'DONE')    AS done_units,"
          + "     count(*) FILTER (WHERE status = 'FAILED')  AS failed_units,"
          + "     count(*) FILTER (WHERE status = 'SKIPPED') AS skipped_units,"
          + "     COALESCE(sum(records_fetched),0)   AS fetched,"
          + "     COALESCE(sum(records_saved),0)     AS saved,"
          + "     COALESCE(sum(records_duplicate),0) AS dup,"
          + "     COALESCE(sum(records_invalid),0)   AS inval,"
          + "     COALESCE(sum(records_failed),0)    AS failed"
          + "   FROM dw_operation_checkpoint WHERE operation_id = ?1 GROUP BY operation_id"
          + " ) s WHERE o.id = ?1 AND s.operation_id = o.id")
            .setParameter(1, operationId)
            .executeUpdate();
    }

    @Transactional
    public void recountInstruments(long operationId) {
        em.createNativeQuery(
            "UPDATE dw_operation o SET total_instruments = s.n, updated_at = CURRENT_TIMESTAMP"
          + " FROM (SELECT operation_id, count(DISTINCT symbol) AS n FROM dw_operation_checkpoint"
          + "       WHERE operation_id = ?1 GROUP BY operation_id) s"
          + " WHERE o.id = ?1 AND s.operation_id = o.id")
            .setParameter(1, operationId).executeUpdate();
    }

    /**
     * Close an operation out, choosing the status from what the checkpoints actually say.
     *
     * <p>The caller does not get to declare success. The specification is explicit that an
     * operation with work left must not be marked completed, so the status is derived: anything
     * not DONE means PARTIALLY_COMPLETED, and that is what makes Fetch Remaining Data offerable
     * afterwards instead of the run looking finished.
     */
    @Transactional
    public String finish(long operationId) {
        rollUp(operationId);
        Map<String, Object> sum = checkpointSummary(operationId);
        long total = num(sum.get("total_units"));
        long done = num(sum.get("completed_units"));
        long failed = num(sum.get("failed_units"));
        // Already gathered by checkpointSummary; they were simply not being used, which is why
        // an operation that fetched nothing because the provider holds nothing reported the same
        // status as one that half-finished.
        long skipped = num(sum.get("skipped_units"));
        long saved = num(sum.get("records_saved"));

        String status = finalStatusFor(total, done, failed, skipped, saved);

        em.createNativeQuery(
            "UPDATE dw_operation SET status = ?2, completed_at = CURRENT_TIMESTAMP,"
          + " last_progress_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP,"
          + " current_symbol = NULL WHERE id = ?1")
            .setParameter(1, operationId).setParameter(2, status).executeUpdate();
        log.info("[DW] Operation {} finished as {} ({}/{} units done)", operationId, status, done, total);
        return status;
    }

    /** Record an interruption with its reason and the checkpoint it stopped at. */
    @Transactional
    public void interrupt(long operationId, String reason, String detail) {
        rollUp(operationId);
        em.createNativeQuery(
            "UPDATE dw_operation SET status = 'INTERRUPTED', interruption_reason = ?2,"
          + " interruption_detail = ?3, interrupted_at = CURRENT_TIMESTAMP,"
          + " updated_at = CURRENT_TIMESTAMP WHERE id = ?1 AND status IN ('QUEUED','RUNNING')")
            .setParameter(1, operationId)
            .setParameter(2, upper(reason == null ? "UNKNOWN" : reason))
            .setParameter(3, detail)
            .executeUpdate();
    }

    @Transactional
    public void cancel(long operationId, String detail) {
        rollUp(operationId);
        em.createNativeQuery(
            "UPDATE dw_operation SET status = 'CANCELLED', interruption_reason = 'CANCELLED',"
          + " interruption_detail = ?2, interrupted_at = CURRENT_TIMESTAMP,"
          + " stop_requested = 1, updated_at = CURRENT_TIMESTAMP"
          + " WHERE id = ?1 AND status IN ('QUEUED','RUNNING')")
            .setParameter(1, operationId).setParameter(2, detail).executeUpdate();
    }

    /** Co-operative stop: the fetch loop checks this and stops at a unit boundary. */
    @Transactional
    public void requestStop(long operationId) {
        em.createNativeQuery("UPDATE dw_operation SET stop_requested = 1,"
            + " updated_at = CURRENT_TIMESTAMP WHERE id = ?1")
            .setParameter(1, operationId).executeUpdate();
    }

    public boolean stopRequested(long operationId) {
        Object v = em.createNativeQuery(
            "SELECT COALESCE(stop_requested,0) FROM dw_operation WHERE id = ?1")
            .setParameter(1, operationId).getResultList().stream().findFirst().orElse(0);
        return v instanceof Number n && n.intValue() == 1;
    }

    // ═════════════════════════════════════════════════════════════════════════════
    //  Interruption detection after a restart
    // ═════════════════════════════════════════════════════════════════════════════

    /**
     * On startup, every operation still marked live is by definition interrupted.
     *
     * <p>Nothing can be running yet - this process has only just come up and no fetch loop has
     * started - so a RUNNING row is the fingerprint of the previous process dying. Marking them
     * here is what turns a silent loss into something the Monitor can show and the user can
     * resume. {@code REQUIRES_NEW} so a failure here cannot take the application start down
     * with it: losing the sweep is bad, failing to boot is worse.
     */
    @EventListener(ApplicationReadyEvent.class)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void detectInterruptedAfterRestart() {
        try {
            // Any checkpoint left RUNNING is also not done. Put it back to PENDING so the
            // remaining-work query picks it up; its attempt_count already records the try.
            int units = em.createNativeQuery(
                "UPDATE dw_operation_checkpoint SET status = 'PENDING', updated_at = CURRENT_TIMESTAMP"
              + " WHERE status = 'RUNNING'").executeUpdate();

            int ops = em.createNativeQuery(
                "UPDATE dw_operation SET status = 'INTERRUPTED',"
              + " interruption_reason = 'SERVER_RESTART',"
              + " interruption_detail = 'The application restarted while this operation was running."
              + " Completed work is preserved; use Fetch Remaining Data to continue.',"
              + " interrupted_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP,"
              + " current_symbol = NULL"
              + " WHERE status IN ('QUEUED','RUNNING')").executeUpdate();

            // The backfill keeps its own job rows, and its stale check is lazy - it only runs
            // when somebody starts another job. Correct those here too, or a dead job reads
            // 'running' forever and the envelope sync keeps copying that across.
            int jobs = markBackfillJobsInterruptedAfterRestart();

            if (ops > 0 || units > 0 || jobs > 0) {
                log.warn("[DW] Startup recovery: {} operation(s) marked INTERRUPTED, {} checkpoint(s)"
                       + " returned to PENDING, {} backfill job(s) closed as interrupted."
                       + " Their completed work is intact.", ops, units, jobs);
            }
        } catch (Exception e) {
            log.error("[DW] Startup interruption sweep failed: {}", e.getMessage(), e);
        }
    }

    // ═════════════════════════════════════════════════════════════════════════════
    //  Dhan historical backfill: linked, not copied
    //
    //  The backfill already records more about itself than this service could: a job
    //  envelope in dhan_historical_jobs, per-month progress in dhan_backfill_batches, and
    //  per-instrument failures and skips in dhan_historical_errors - which is also what
    //  retryFailed() reads. Copying any of that into dw_operation_checkpoint would be a
    //  second copy of the same facts, free to drift from the first, and the brief forbids
    //  duplicate tables for good reason.
    //
    //  So a backfill gets a dw_operation ENVELOPE pointing at its job via source_job_id,
    //  and its outstanding work is DERIVED from those tables on demand. What the envelope
    //  adds is the four things the backfill genuinely lacks:
    //
    //    1. one history and one vocabulary across every data type, not just this fetcher
    //    2. typed interruption reasons from the specification's list, instead of a single
    //       generic 'failed' message
    //    3. recovery lineage - linked attempt IDs
    //    4. interruption detection at STARTUP. markStaleJobs() only runs when somebody
    //       starts another job, so a restart leaves rows reading 'running' indefinitely
    //       with nobody told.
    // ═════════════════════════════════════════════════════════════════════════════

    /** Statuses dhan_historical_jobs uses while it still owns its work. */
    private static final List<String> BACKFILL_LIVE = List.of("queued", "running", "stopping");

    /**
     * Open the envelope for a backfill job that has just been created.
     *
     * <p>total_expected is left NULL deliberately. At this point the instrument scope has not
     * been resolved - runJob() works it out - so any figure here would be a guess, and the
     * brief says twice not to invent record estimates. The UI shows an indeterminate bar
     * until the real count is known.
     */
    @Transactional
    public Map<String, Object> registerBackfill(Long userId, Long institutionId, long jobId,
                                                String mode, Integer intervalMinutes,
                                                String exchanges, String segments,
                                                String instrumentFilter,
                                                String fromDate, String toDate) {
        Map<String, Object> existing = bySourceJob(jobId);
        if (existing != null) return existing;   // never two envelopes for one job

        Map<String, Object> req = new LinkedHashMap<>();
        // First exchange only: the envelope describes one market, and the backfill's own row
        // keeps the full list it was given.
        req.put("exchange", firstToken(exchanges, "NSE"));
        req.put("segment", firstToken(segments, null));
        req.put("dataCategory", "TECHNICAL");
        req.put("dataType", mode == null || mode.isBlank() ? "DAILY" : upper(mode));
        req.put("operationType", "FULL");
        req.put("timeframe", "INTRADAY".equals(upper(mode)) && intervalMinutes != null
            ? intervalMinutes + "m" : upper(mode));
        req.put("provider", "Dhan");
        req.put("instrumentScope", "FILTERED");
        req.put("instrumentFilter", instrumentFilter);
        req.put("fromDate", fromDate);
        req.put("toDate", toDate);
        req.put("sourceJobId", jobId);
        req.put("message", "Dhan historical backfill job " + jobId + ".");
        try {
            return startOrReuse(userId, institutionId, req);
        } catch (Exception e) {
            // Bookkeeping must never stop a fetch. A missing envelope costs visibility; a
            // refused backfill costs market data.
            log.warn("[DW] Could not open an envelope for backfill job {}: {}", jobId, e.getMessage());
            return null;
        }
    }

    /**
     * Bring a backfill's envelope in line with the job's own record.
     *
     * <p>Everything is read back from dhan_historical_jobs rather than passed in, so the
     * envelope cannot claim something the job itself does not say. Safe to call as often as
     * the caller likes.
     */
    @Transactional
    @SuppressWarnings("unchecked")
    public void syncFromBackfillJob(long jobId) {
        try {
            List<Object[]> rows = em.createNativeQuery(
                "SELECT COALESCE(status,''), COALESCE(message,''), COALESCE(total_instruments,0),"
              + " COALESCE(processed_instruments,0), COALESCE(successful_instruments,0),"
              + " COALESCE(failed_instruments,0), COALESCE(skipped_instruments,0),"
              + " COALESCE(imported_candles,0), COALESCE(current_symbol,''),"
              + " COALESCE(total_chunks,0), COALESCE(processed_chunks,0)"
              + " FROM dhan_historical_jobs WHERE id = ?1")
                .setParameter(1, jobId).getResultList();
            if (rows.isEmpty()) return;
            Object[] r = rows.get(0);

            Map<String, Object> op = bySourceJob(jobId);
            if (op == null) return;
            long opId = num(op.get("id"));

            String jobStatus = String.valueOf(r[0]).toLowerCase(Locale.ROOT);
            String message = String.valueOf(r[1]);
            int totalInstruments = ((Number) r[2]).intValue();
            int processed = ((Number) r[3]).intValue();
            int success = ((Number) r[4]).intValue();
            int failed = ((Number) r[5]).intValue();
            int skipped = ((Number) r[6]).intValue();
            long imported = ((Number) r[7]).longValue();
            String currentSymbol = String.valueOf(r[8]);
            long totalChunks = ((Number) r[9]).longValue();

            String status = mapBackfillStatus(jobStatus, success, failed, processed,
                                              totalInstruments, message);
            String reason = interruptionReasonFor(jobStatus, message);

            em.createNativeQuery(
                "UPDATE dw_operation SET status = ?2, message = ?3,"
              + " total_instruments = ?4, processed_instruments = ?5, successful_instruments = ?6,"
              + " failed_instruments = ?7, skipped_instruments = ?8, records_saved = ?9,"
              + " records_fetched = ?9,"
              // Only set once the job actually knows its workload, so an unknown total stays
              // NULL and the UI keeps showing an indeterminate bar rather than a made-up one.
              + " total_expected = CASE WHEN ?10 > 0 THEN ?10 ELSE total_expected END,"
              + " current_symbol = NULLIF(?11,''),"
              // CAST on the reason parameter, every time it appears. It is only ever compared
              // with IS NULL, and PostgreSQL cannot infer a type from that - it rejects the
              // whole statement with 42P18 "could not determine data type of parameter $13".
              // Seen on the server on 2026-11-29 against backfill job 15: every sync failed, so
              // the Operation Monitor showed a backfill that never progressed. The same fix is
              // already applied to the scope parameters in list() and statusCounts(); this
              // statement was missed.
              + " interruption_reason = CASE WHEN CAST(?12 AS VARCHAR) IS NULL"
              + "                            THEN interruption_reason ELSE CAST(?12 AS VARCHAR) END,"
              + " interruption_detail = CASE WHEN CAST(?12 AS VARCHAR) IS NULL"
              + "                            THEN interruption_detail ELSE ?3 END,"
              + " interrupted_at = CASE WHEN CAST(?12 AS VARCHAR) IS NULL"
              + "                       THEN interrupted_at ELSE CURRENT_TIMESTAMP END,"
              + " completed_at = CASE WHEN ?2 IN ('COMPLETED','PARTIALLY_COMPLETED','FAILED','CANCELLED')"
              + "                     THEN COALESCE(completed_at, CURRENT_TIMESTAMP) ELSE completed_at END,"
              + " last_progress_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP"
              + " WHERE id = ?1")
                .setParameter(1, opId)
                .setParameter(2, status)
                .setParameter(3, message)
                .setParameter(4, totalInstruments)
                .setParameter(5, processed)
                .setParameter(6, success)
                .setParameter(7, failed)
                .setParameter(8, skipped)
                .setParameter(9, imported)
                .setParameter(10, totalChunks)
                .setParameter(11, currentSymbol)
                .setParameter(12, reason)
                .executeUpdate();
        } catch (Exception e) {
            log.warn("[DW] Could not sync backfill job {} to its envelope: {}", jobId, e.getMessage());
        }
    }

    /**
     * The backfill's status in this service's vocabulary.
     *
     * <p>A 'completed' job with failures is PARTIALLY_COMPLETED, not COMPLETED. The
     * specification is explicit that an operation with work outstanding must not read as
     * completed, and the backfill's own 'completed' means "the loop reached the end", which is
     * not the same statement.
     */
    static String mapBackfillStatus(String jobStatus, int success, int failed,
                                    int processed, int totalInstruments, String message) {
        switch (jobStatus == null ? "" : jobStatus) {
            case "queued":   return "QUEUED";
            case "running":
            case "stopping": return "RUNNING";
            // 'stopped' carries two very different events. The backfill uses it for a user
            // pressing Stop AND for its own restart recovery, whose message reads "Stopped
            // because the application restarted while this backfill was running" - seen on
            // jobs 19, 20 and 16 in this database. Reporting a restart as CANCELLED would
            // blame the operator for a crash and file it under Cancelled, where nobody looks
            // for work that still needs finishing.
            case "stopped":  return looksLikeRestart(message) ? "INTERRUPTED" : "CANCELLED";
            case "failed":
                // Some work landed before it died, so the rest is resumable rather than lost.
                return (success > 0) ? "PARTIALLY_COMPLETED" : "FAILED";
            case "completed":
                if (failed > 0) return "PARTIALLY_COMPLETED";
                if (totalInstruments > 0 && processed < totalInstruments) return "PARTIALLY_COMPLETED";
                return "COMPLETED";
            default:         return "RUNNING";
        }
    }

    /**
     * Which of the specification's interruption reasons this job's own message describes.
     *
     * <p>Returns null when the job did not stop abnormally, so a sync never stamps an
     * interruption onto a healthy operation. The message is matched because that is where the
     * backfill records the cause - it has no reason column of its own.
     */
    static String interruptionReasonFor(String jobStatus, String message) {
        String st = jobStatus == null ? "" : jobStatus;
        if ("stopped".equals(st)) {
            // Same distinction as mapBackfillStatus: a restart is not a cancellation.
            return looksLikeRestart(message) ? "SERVER_RESTART" : "CANCELLED";
        }
        if (!"failed".equals(st)) return null;
        String m = message == null ? "" : message.toLowerCase(Locale.ROOT);
        if (m.contains("no progress was recorded"))                      return "SERVER_RESTART";
        if (m.contains("token is expired") || m.contains("dh-901")
            || m.contains("invalid_authentication") || m.contains("reconnect")) return "API_UNAVAILABLE";
        if (m.contains("rate limit") || m.contains("too many requests"))  return "RATE_LIMIT";
        if (m.contains("timeout") || m.contains("timed out"))             return "API_TIMEOUT";
        if (m.contains("connection") || m.contains("unreachable")
            || m.contains("unknownhost") || m.contains("network"))        return "NETWORK";
        if (m.contains("database") || m.contains("sql"))                  return "DB_FAILURE";
        return "UNKNOWN";
    }

    /**
     * Does this job's message describe the application restarting under it?
     *
     * <p>Matched on the message because the backfill has only one status - 'stopped' - for both
     * a deliberate stop and its own restart recovery, and the two need opposite treatment.
     */
    static boolean looksLikeRestart(String message) {
        if (message == null) return false;
        String m = message.toLowerCase(Locale.ROOT);
        return m.contains("application restarted")
            || m.contains("no progress was recorded")
            || m.contains("interrupted by an application restart");
    }

    /** The envelope for a backfill job, or null. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> bySourceJob(long jobId) {
        List<Object[]> rows = em.createNativeQuery(
            "SELECT " + COLUMNS + " FROM dw_operation WHERE source_job_id = ?1 ORDER BY id DESC")
            .setParameter(1, jobId).setMaxResults(1).getResultList();
        return rows.isEmpty() ? null : toMap(rows.get(0));
    }

    /**
     * What a backfill still has to do, read from its OWN tables rather than from a copy.
     *
     * <p>Two kinds of outstanding work, and they need different handling, so they are
     * reported separately rather than summed into one misleading number:
     *
     * <ul>
     *   <li>monthly windows whose batch never completed - these resume</li>
     *   <li>instruments that failed inside a completed window - these retry</li>
     * </ul>
     *
     * <p>Note what is NOT here: instruments that simply have no data for a window. The
     * backfill records those as SKIPPED, and re-asking a provider for data it has already
     * said it does not hold spends a rate-limited call to learn nothing.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> remainingForBackfill(long jobId) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> windows = new ArrayList<>();
        List<Map<String, Object>> failures = new ArrayList<>();
        try {
            List<Object[]> b = em.createNativeQuery(
                "SELECT batch_index, COALESCE(month_label,''), from_date, to_date,"
              + " COALESCE(status,''), COALESCE(failed_instruments,0), COALESCE(error_message,'')"
              + " FROM dhan_backfill_batches WHERE job_id = ?1"
              + "   AND LOWER(COALESCE(status,'')) NOT IN ('completed')"
              + " ORDER BY batch_index")
                .setParameter(1, jobId).getResultList();
            for (Object[] r : b) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("batch_index", r[0]); m.put("window", r[1]);
                m.put("from_date", r[2]);   m.put("to_date", r[3]);
                m.put("status", r[4]);      m.put("failed_instruments", r[5]);
                m.put("error_message", r[6]);
                windows.add(m);
            }
        } catch (Exception e) {
            log.warn("[DW] Could not read outstanding batches for job {}: {}", jobId, e.getMessage());
        }
        try {
            // FAILED only. SKIPPED means the provider has no data for that window, which is an
            // answer, not an outstanding task.
            List<Object[]> f = em.createNativeQuery(
                "SELECT symbol, MIN(from_date), MAX(to_date), COUNT(*),"
              + "       MIN(COALESCE(error_code,'')), MIN(COALESCE(error_message,''))"
              + " FROM dhan_historical_errors"
              + " WHERE job_id = ?1 AND UPPER(COALESCE(status,'')) = 'FAILED'"
              + " GROUP BY symbol ORDER BY symbol")
                .setParameter(1, jobId).getResultList();
            for (Object[] r : f) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("symbol", r[0]);   m.put("from_date", r[1]); m.put("to_date", r[2]);
                m.put("failures", r[3]); m.put("error_code", r[4]); m.put("error_message", r[5]);
                failures.add(m);
            }
        } catch (Exception e) {
            log.warn("[DW] Could not read failed symbols for job {}: {}", jobId, e.getMessage());
        }
        out.put("source", "dhan_historical_jobs");
        out.put("pending_windows", windows);
        out.put("failed_symbols", failures);
        out.put("pending_window_count", windows.size());
        out.put("failed_symbol_count", failures.size());
        return out;
    }

    /**
     * Mark every backfill job that is still 'running' as stale, at STARTUP.
     *
     * <p>The backfill has markStaleJobs(), but it only runs when somebody starts another job -
     * so after a restart a dead job reads 'running' indefinitely and nobody is told. This runs
     * once on boot, where nothing can legitimately still be executing.
     *
     * @return how many jobs were corrected.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int markBackfillJobsInterruptedAfterRestart() {
        try {
            return em.createNativeQuery(
                "UPDATE dhan_historical_jobs SET status = 'failed', completed_at = ?1, updated_at = ?1,"
              + " message = 'Dhan historical backfill was interrupted by an application restart."
              + " The work already saved is intact - use Fetch Remaining Data or Retry Failed to"
              + " continue the rest.'"
              + " WHERE status IN ('queued','running','stopping')")
                .setParameter(1, java.time.LocalDateTime.now().toString())
                .executeUpdate();
        } catch (Exception e) {
            log.warn("[DW] Could not sweep stale backfill jobs: {}", e.getMessage());
            return 0;
        }
    }

    private static String firstToken(String csv, String dflt) {
        if (csv == null || csv.isBlank()) return dflt;
        String first = csv.split(",")[0].trim();
        return first.isEmpty() ? dflt : first.toUpperCase(Locale.ROOT);
    }

    // ═════════════════════════════════════════════════════════════════════════════
    //  Recovery
    // ═════════════════════════════════════════════════════════════════════════════

    /**
     * Open a recovery attempt against an interrupted or partially completed operation.
     *
     * <p>A new operation row is created pointing at the original, rather than the original being
     * reopened. Both then survive: the first attempt keeps its own outcome and timings, and the
     * audit trail shows what was recovered and when, which a reopened row would erase.
     *
     * <p>The original scope - exchange, data type, timeframe, date range - is copied from the
     * parent, never recomputed. Recomputing would quietly widen a recovery into a different
     * operation from the one being recovered.
     *
     * @param mode REMAINING to carry over every unit that is not DONE, RETRY for the failed
     *             ones only.
     */
    @Transactional
    public Map<String, Object> startRecovery(Long userId, Long institutionId,
                                             long parentOperationId, String mode) {
        Map<String, Object> parent = byId(parentOperationId);
        if (parent == null) throw new IllegalArgumentException("No operation " + parentOperationId);

        String m = upper(mode == null ? "REMAINING" : mode);
        boolean retryOnly = "RETRY".equals(m);

        Map<String, Object> req = new LinkedHashMap<>();
        req.put("exchange", parent.get("exchange"));
        req.put("segment", parent.get("segment"));
        req.put("dataCategory", parent.get("data_category"));
        req.put("dataType", parent.get("data_type"));
        req.put("operationType", retryOnly ? "RETRY" : "REMAINING");
        req.put("timeframe", parent.get("timeframe"));
        req.put("provider", parent.get("provider"));
        req.put("instrumentScope", parent.get("instrument_scope"));
        req.put("instrumentFilter", parent.get("instrument_filter"));
        req.put("fromDate", parent.get("from_date"));
        req.put("toDate", parent.get("to_date"));
        req.put("parentOperationId", parentOperationId);
        req.put("recoveryAttempt", intOr(parent.get("recovery_attempt"), 0) + 1);
        req.put("sourceJobId", parent.get("source_job_id"));
        req.put("message", retryOnly
            ? "Retrying the failed records of " + parent.get("operation_code")
            : "Fetching the remaining records of " + parent.get("operation_code"));

        // startOrReuse's duplicate guard is on (user, category, data type), so a recovery
        // started while the parent is still live would be refused. The parent is interrupted or
        // partially completed by the time recovery is offered, so that cannot arise here - but
        // if it somehow does, the caller gets the live operation back and shows its progress,
        // which is the right answer rather than a second writer on the same data.
        Map<String, Object> recovery = startOrReuse(userId, institutionId, req);
        if (Boolean.TRUE.equals(recovery.get("reused"))) return recovery;

        long newId = num(recovery.get("id"));

        // Carry the outstanding units across, preserving their identity so that what was
        // already DONE in the parent is never fetched again.
        String statusFilter = retryOnly ? "= 'FAILED'" : "<> '" + CHECKPOINT_DONE + "'";
        int carried = em.createNativeQuery(
            "INSERT INTO dw_operation_checkpoint (operation_id, exchange, symbol, data_type,"
          + " timeframe, chunk_index, chunk_label, from_date, to_date, status)"
          + " SELECT ?1, exchange, symbol, data_type, timeframe, chunk_index, chunk_label,"
          + "        from_date, to_date, 'PENDING'"
          + " FROM dw_operation_checkpoint WHERE operation_id = ?2 AND status " + statusFilter
          + " ON CONFLICT DO NOTHING")
            .setParameter(1, newId)
            .setParameter(2, parentOperationId)
            .executeUpdate();

        recountInstruments(newId);
        recovery = byId(newId);
        if (recovery != null) {
            recovery.put("reused", false);
            recovery.put("carried_units", carried);
            recovery.put("parent_operation_code", parent.get("operation_code"));
        }
        log.info("[DW] Recovery {} opened against {} in mode {} with {} unit(s) to do",
                 recovery == null ? newId : recovery.get("operation_code"),
                 parent.get("operation_code"), m, carried);
        return recovery;
    }

    /** The original plus every recovery attempt, oldest first - the operation's full history. */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> lineage(long operationId) {
        Map<String, Object> op = byId(operationId);
        if (op == null) return List.of();
        long root = op.get("parent_operation_id") == null
            ? operationId : num(op.get("parent_operation_id"));
        List<Object[]> rows = em.createNativeQuery(
            "SELECT " + COLUMNS + " FROM dw_operation"
          + " WHERE id = ?1 OR parent_operation_id = ?1 ORDER BY id")
            .setParameter(1, root).getResultList();
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Object[] r : rows) out.add(toMap(r));
        return out;
    }

    // ═════════════════════════════════════════════════════════════════════════════
    //  Reads for the Monitor
    // ═════════════════════════════════════════════════════════════════════════════

    /**
     * Operations for one Monitor tab.
     *
     * @param group active | completed | interrupted | failed | cancelled | manual | all
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> list(Long userId, Long institutionId, String group,
                                    int page, int size) {
        String g = (group == null ? "all" : group).trim().toLowerCase(Locale.ROOT);
        String where = switch (g) {
            case "active"      -> " AND status IN ('QUEUED','RUNNING')";
            case "completed"   -> " AND status IN ('COMPLETED','PARTIALLY_COMPLETED')";
            case "interrupted" -> " AND status = 'INTERRUPTED'";
            case "failed"      -> " AND status = 'FAILED'";
            case "cancelled"   -> " AND status = 'CANCELLED'";
            case "manual"      -> " AND operation_type = 'MANUAL_IMPORT'";
            case "review"      -> " AND status = 'AWAITING_REVIEW'";
            default            -> "";
        };
        int p = Math.max(1, page);
        int s = size <= 0 ? 25 : Math.min(size, 200);

        // Scoped to the institution, and to the user when one is given, so one operator's
        // operations are not shown as another's.
        // CAST on every nullable parameter: with a bare "?1 IS NULL" Postgres cannot infer the
        // parameter's type and rejects the statement outright.
        String scope = " WHERE (CAST(?1 AS BIGINT) IS NULL OR institution_id = CAST(?1 AS BIGINT))"
                     + " AND (CAST(?2 AS BIGINT) IS NULL OR user_id = CAST(?2 AS BIGINT))";

        Object total = em.createNativeQuery(
            "SELECT count(*) FROM dw_operation" + scope + where)
            .setParameter(1, institutionId).setParameter(2, userId).getSingleResult();

        List<Object[]> rows = em.createNativeQuery(
            "SELECT " + COLUMNS + " FROM dw_operation" + scope + where + " ORDER BY id DESC")
            .setParameter(1, institutionId).setParameter(2, userId)
            .setFirstResult((p - 1) * s).setMaxResults(s)
            .getResultList();

        List<Map<String, Object>> items = new ArrayList<>(rows.size());
        for (Object[] r : rows) items.add(toMap(r));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("group", g);
        out.put("page", p);
        out.put("size", s);
        out.put("total", ((Number) total).longValue());
        out.put("operations", items);
        return out;
    }

    /** Counts per Monitor tab, for the badges on the tab strip. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> statusCounts(Long userId, Long institutionId) {
        List<Object[]> rows = em.createNativeQuery(
            "SELECT status, count(*) FROM dw_operation"
          + " WHERE (CAST(?1 AS BIGINT) IS NULL OR institution_id = CAST(?1 AS BIGINT))"
          + "   AND (CAST(?2 AS BIGINT) IS NULL OR user_id = CAST(?2 AS BIGINT))"
          + " GROUP BY status")
            .setParameter(1, institutionId).setParameter(2, userId).getResultList();
        Map<String, Object> counts = new LinkedHashMap<>();
        for (Object[] r : rows) counts.put(String.valueOf(r[0]), ((Number) r[1]).longValue());
        return counts;
    }

    /** One operation with its checkpoint summary and lineage - what the popup reopens into. */
    public Map<String, Object> detail(long operationId) {
        Map<String, Object> op = byId(operationId);
        if (op == null) return null;
        op.put("checkpoints", checkpointSummary(operationId));
        op.put("lineage", lineage(operationId));
        // Explicit: the UI must not compute a percentage when the workload is unknown.
        Long expected = op.get("total_expected") == null ? null : num(op.get("total_expected"));
        op.put("progress_determinate", expected != null && expected > 0);
        return op;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> byId(long id) {
        List<Object[]> rows = em.createNativeQuery(
            "SELECT " + COLUMNS + " FROM dw_operation WHERE id = ?1")
            .setParameter(1, id).getResultList();
        return rows.isEmpty() ? null : toMap(rows.get(0));
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> byCode(String code) {
        List<Object[]> rows = em.createNativeQuery(
            "SELECT " + COLUMNS + " FROM dw_operation WHERE operation_code = ?1")
            .setParameter(1, code).getResultList();
        return rows.isEmpty() ? null : toMap(rows.get(0));
    }

    // ═════════════════════════════════════════════════════════════════════════════
    //  Plumbing
    // ═════════════════════════════════════════════════════════════════════════════

    /**
     * The closing status an operation earns from what its checkpoints actually say.
     *
     * <p>Extracted and static so the rule can be tested without a database, because it is the
     * invariant the whole recovery feature rests on: the specification states that an operation
     * must NOT be marked completed while records remain pending. A caller never gets to declare
     * success - if any unit is not DONE the operation closes as PARTIALLY_COMPLETED, which is
     * what keeps Fetch Remaining Data offerable afterwards instead of the run looking finished
     * and the gap becoming permanent.
     *
     * @param total  units in scope
     * @param done   units with status DONE
     * @param failed units with status FAILED
     */
    /** Kept so existing callers compile; a run with no skip or save detail cannot be told apart. */
    static String finalStatusFor(long total, long done, long failed) {
        return finalStatusFor(total, done, failed, 0, done > 0 ? 1 : 0);
    }

    /**
     * The status an operation actually finished in, from what the checkpoints say.
     *
     * <p>L.23 separates processing completion from data availability, and the distinction is the
     * whole point: "every chunk was attempted" and "the data is here" are different claims, and
     * the specification is explicit that the first must not be reported as the second.
     *
     * <ul>
     *   <li>NO_DATA_AVAILABLE - everything was dealt with and the provider confirmed it holds
     *       nothing. Not a failure and not worth retrying; repeatedly asking for permanently
     *       absent data is what L.23 asks to avoid.</li>
     *   <li>PARTIALLY_UPDATED - every unit was dealt with and some data was persisted, but
     *       failures remain. The database moved; synchronisation did not finish.</li>
     *   <li>RETRY_PENDING - units failed and work is still outstanding. Recoverable, so it is
     *       named as such rather than buried in PARTIALLY_COMPLETED where nobody would retry
     *       it.</li>
     *   <li>PARTIALLY_COMPLETED - progress was made and units remain.</li>
     *   <li>FAILED - in scope, nothing achieved.</li>
     * </ul>
     *
     * <p>Skipped units count as DEALT WITH, not outstanding. A unit the provider has confirmed
     * empty is finished business; leaving it in the remaining count makes an operation look
     * incomplete forever and invites a retry that cannot succeed.
     */
    static String finalStatusFor(long total, long done, long failed, long skipped, long saved) {
        // Nothing was in scope. Genuinely complete - there was no work, which is different from
        // work that was skipped.
        if (total <= 0) return "COMPLETED";

        long dealtWith = done + skipped;
        if (dealtWith >= total) {
            // Everything was attempted and nothing was stored, with the provider confirming it
            // holds nothing for at least some of it. That is an availability answer, not a
            // processing failure, and reporting it as COMPLETED is the exact confusion L.23
            // names.
            if (saved <= 0 && skipped > 0) return "NO_DATA_AVAILABLE";
            // Dealt with, some data persisted, failures left over.
            if (failed > 0) return "PARTIALLY_UPDATED";
            return "COMPLETED";
        }

        // Work outstanding AND explicit failures: recoverable, and named so a retry is offered.
        if (failed > 0) return "RETRY_PENDING";
        // Some progress and units remain.
        if (dealtWith > 0) return "PARTIALLY_COMPLETED";
        // In scope, nothing done, nothing explicitly failed - the run never achieved anything.
        return "FAILED";
    }

    /** Matches one unit of work. Shared so the match can never differ between writers. */
    private static final String UNIT_MATCH =
        "operation_id = ?1 AND symbol = ?2 AND data_type = ?3"
      + " AND COALESCE(timeframe,'') = COALESCE(?4,'')"
      + " AND COALESCE(chunk_index,-1) = COALESCE(?5,-1)";

    private static final String COLUMNS =
        "id, operation_code, user_id, institution_id, exchange, segment, data_category, data_type,"
      + " operation_type, timeframe, provider, instrument_scope, instrument_filter, from_date,"
      + " to_date, status, total_expected, total_instruments, processed_instruments,"
      + " successful_instruments, failed_instruments, skipped_instruments, records_fetched,"
      + " records_saved, records_duplicate, records_invalid, records_failed, current_symbol,"
      + " message, interruption_reason, interruption_detail, interrupted_at, parent_operation_id,"
      + " recovery_attempt, source_job_id, stop_requested, started_at, last_progress_at,"
      + " completed_at, created_at, updated_at";

    private static final String[] KEYS = {
        "id", "operation_code", "user_id", "institution_id", "exchange", "segment",
        "data_category", "data_type", "operation_type", "timeframe", "provider",
        "instrument_scope", "instrument_filter", "from_date", "to_date", "status",
        "total_expected", "total_instruments", "processed_instruments", "successful_instruments",
        "failed_instruments", "skipped_instruments", "records_fetched", "records_saved",
        "records_duplicate", "records_invalid", "records_failed", "current_symbol", "message",
        "interruption_reason", "interruption_detail", "interrupted_at", "parent_operation_id",
        "recovery_attempt", "source_job_id", "stop_requested", "started_at", "last_progress_at",
        "completed_at", "created_at", "updated_at"
    };

    static Map<String, Object> toMap(Object[] r) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < KEYS.length && i < r.length; i++) {
            Object v = r[i];
            m.put(KEYS[i], v == null ? null : (v instanceof java.sql.Timestamp t ? t.toString() : v));
        }
        return m;
    }

    private static String str(Object o, String dflt) {
        if (o == null) return dflt;
        String s = String.valueOf(o).trim();
        return s.isEmpty() ? dflt : s;
    }

    private static String upper(String s) {
        return s == null ? null : s.trim().toUpperCase(Locale.ROOT);
    }

    private static Integer intOrNull(Object o) {
        return o instanceof Number n ? n.intValue() : null;
    }

    private static int intOr(Object o, int dflt) {
        return o instanceof Number n ? n.intValue() : dflt;
    }

    private static Long longOrNull(Object o) {
        return o instanceof Number n ? n.longValue() : null;
    }

    private static long num(Object o) {
        return o instanceof Number n ? n.longValue() : 0L;
    }
}
