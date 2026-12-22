package com.traderakshak.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Manual data entry, bulk upload, approval and application.
 *
 * <p>The write path of last resort. Everything here exists because an automated fetch sometimes
 * cannot get the data - the provider has a gap, the figure needs reading off a filing by eye, or
 * a stored record is simply wrong - and the alternative to a controlled manual path is people
 * editing the database directly, with no validation, no evidence and no audit trail.
 *
 * <p>The decisions that matter, and why:
 *
 * <ul>
 *   <li><b>A correction UPDATES in place; it never inserts.</b> The candle table's unique key is
 *       (broker, security, segment, mode, interval, time), but every reader looks rows up by
 *       symbol, trade date and mode. So inserting a manual row beside an existing broker row
 *       for the same session would not replace it - it would create a SECOND bar that readers
 *       see alongside the first. A correction therefore updates the row that is there, and
 *       refuses when there is nothing to correct.</li>
 *   <li><b>A new record refuses if anything already exists for that session.</b> Same reason
 *       from the other direction: that is the only way to be sure a manual insert cannot
 *       shadow a real bar.</li>
 *   <li><b>The before-image is captured at application time</b>, inside the same transaction as
 *       the write. Captured at proposal time it could be stale by the moment of application,
 *       and then a reversal would restore a value that was never there.</li>
 * </ul>
 */
@Service
public class ManualDataService {

    private static final Logger log = LoggerFactory.getLogger(ManualDataService.class);
    private static final DateTimeFormatter CODE_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final ObjectMapper JSON = new ObjectMapper();

    /** Columns a manual technical correction is allowed to touch. */
    private static final List<String> TECHNICAL_FIELDS = List.of(
        "open", "high", "low", "close", "prev_close", "vwap", "volume",
        "turnover", "delivery_volume", "delivery_pct");

    /** Header the CSV template publishes, and the order the parser expects. */
    public static final List<String> TECHNICAL_TEMPLATE = List.of(
        "exchange", "symbol", "instrument_id", "trade_date", "timeframe",
        "open", "high", "low", "close", "previous_close", "volume",
        "turnover", "vwap", "delivery_quantity", "delivery_percentage", "source", "remarks");

    public static final List<String> FUNDAMENTAL_TEMPLATE = List.of(
        "symbol", "financial_year", "period_label", "period_end_date", "publication_date",
        "statement_basis", "revenue", "total_income", "operating_profit", "ebitda", "pbt",
        "tax", "pat", "eps", "total_assets", "total_liabilities", "borrowings", "net_worth",
        "cash_flow_operations", "promoter_holding", "promoter_pledge", "fii_holding",
        "dii_holding", "public_holding", "source_name", "source_type", "reference_document",
        "source_date", "remarks");

    private final EntityManager em;

    public ManualDataService(EntityManager em) {
        this.em = em;
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Single entry
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Validate and record one manual entry as a DRAFT.
     *
     * <p>An invalid row is still SAVED, with its reasons attached and validation_status=INVALID.
     * The brief forbids silently modifying what fails validation, and discarding it is just as
     * unhelpful: the user needs to see the row and the reason in order to fix it. What an
     * invalid row cannot do is be submitted - that is refused at submit().
     */
    @Transactional
    public Map<String, Object> createEntry(Long userId, Long institutionId,
                                           Map<String, Object> req) {
        String category = upper(str(req.get("dataCategory"), "TECHNICAL"));
        boolean technical = !"FUNDAMENTAL".equals(category);

        ManualDataValidator.Result v = technical
            ? ManualDataValidator.validateTechnical(req, tradingDays())
            : ManualDataValidator.validateFundamental(req);

        String code = nextCode("MAN");
        String proposed = toJson(technical ? pick(req, TECHNICAL_TEMPLATE) : pick(req, FUNDAMENTAL_TEMPLATE));

        em.createNativeQuery(
            "INSERT INTO dw_manual_entry (entry_code, institution_id, data_category, data_type,"
          + " entry_kind, exchange, symbol, instrument_id, trade_date, timeframe,"
          + " financial_year, period_label, publication_date, statement_basis,"
          + " proposed_values, reason_for_change, source_name, source_type, reference_document,"
          + " source_date, remarks, validation_status, validation_errors, status,"
          + " requires_maker_checker, created_by, batch_id, row_number, operation_id)"
          + " VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15,?16,?17,?18,?19,?20,?21,"
          + "         ?22,?23,'DRAFT',?24,?25,?26,?27,?28)")
            .setParameter(1, code)
            .setParameter(2, institutionId)
            .setParameter(3, category)
            .setParameter(4, upper(str(req.get("dataType"), technical ? "DAILY_OHLCV" : "QUARTERLY_RESULT")))
            .setParameter(5, upper(str(req.get("entryKind"), "CORRECTION")))
            .setParameter(6, upper(str(req.get("exchange"), "NSE")))
            .setParameter(7, upper(str(req.get("symbol"), "")))
            .setParameter(8, str(req.get("instrument_id"), null))
            .setParameter(9, str(req.get("trade_date"), null))
            .setParameter(10, str(req.get("timeframe"), null))
            .setParameter(11, str(req.get("financial_year"), null))
            .setParameter(12, str(req.get("period_label"), null))
            .setParameter(13, str(req.get("publication_date"), null))
            .setParameter(14, upper(str(req.get("statement_basis"), null)))
            .setParameter(15, proposed)
            .setParameter(16, str(req.get("reason_for_change"), null))
            .setParameter(17, str(req.get("source_name"), str(req.get("source"), null)))
            .setParameter(18, upper(str(req.get("source_type"), null)))
            .setParameter(19, str(req.get("reference_document"), null))
            .setParameter(20, str(req.get("source_date"), null))
            .setParameter(21, str(req.get("remarks"), null))
            .setParameter(22, v.valid() ? "VALID" : "INVALID")
            .setParameter(23, v.summary().isEmpty() ? null : v.summary())
            // Price and financial corrections demand a second pair of eyes by default. Only an
            // explicit false turns it off, so forgetting the flag errs towards control.
            .setParameter(24, Boolean.FALSE.equals(req.get("requiresMakerChecker")) ? 0 : 1)
            .setParameter(25, userId)
            .setParameter(26, longOrNull(req.get("batchId")))
            .setParameter(27, intOrNull(req.get("rowNumber")))
            .setParameter(28, longOrNull(req.get("operationId")))
            .executeUpdate();

        Map<String, Object> out = byCode(code);
        if (out != null) {
            out.put("validation_valid", v.valid());
            out.put("validation_findings", v.findings().stream().map(Object::toString).toList());
        }
        return out;
    }

    /** Move a draft to SUBMITTED. Refused while the row is invalid. */
    @Transactional
    public Map<String, Object> submit(Long userId, long entryId) {
        Map<String, Object> e = requireEntry(entryId);
        String refusal = ManualDataValidator.transitionRefusal(str(e.get("status"), ""), "SUBMITTED");
        if (refusal != null) throw new IllegalStateException(refusal);
        if ("INVALID".equals(str(e.get("validation_status"), ""))) {
            throw new IllegalStateException(
                "This entry still fails validation and cannot be submitted: "
              + str(e.get("validation_errors"), "see the validation errors"));
        }
        em.createNativeQuery(
            "UPDATE dw_manual_entry SET status='SUBMITTED', submitted_by=?2,"
          + " submitted_at=CURRENT_TIMESTAMP, updated_at=CURRENT_TIMESTAMP WHERE id=?1")
            .setParameter(1, entryId).setParameter(2, userId).executeUpdate();
        return byId(entryId);
    }

    /**
     * Approve or reject, enforcing maker-checker on the server.
     *
     * <p>The rule is checked here and not only in the UI, because a hidden button is not a
     * control - the endpoint is reachable without it.
     */
    @Transactional
    public Map<String, Object> review(Long approverId, long entryId, boolean approve,
                                      String remarks) {
        Map<String, Object> e = requireEntry(entryId);
        String target = approve ? "APPROVED" : "REJECTED";
        String refusal = ManualDataValidator.transitionRefusal(str(e.get("status"), ""), target);
        if (refusal != null) throw new IllegalStateException(refusal);

        if (approve) {
            String mc = ManualDataValidator.makerCheckerRefusal(
                intOf(e.get("requires_maker_checker")) == 1,
                longOrNull(e.get("created_by")), longOrNull(e.get("submitted_by")), approverId);
            if (mc != null) throw new IllegalStateException(mc);
        }
        em.createNativeQuery(
            "UPDATE dw_manual_entry SET status=?2, reviewed_by=?3, reviewed_at=CURRENT_TIMESTAMP,"
          + " approval_remarks=?4, updated_at=CURRENT_TIMESTAMP WHERE id=?1")
            .setParameter(1, entryId).setParameter(2, target)
            .setParameter(3, approverId).setParameter(4, remarks).executeUpdate();
        return byId(entryId);
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Applying an approved entry
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Apply an APPROVED entry to the master data, capturing what it overwrote.
     *
     * <p>One transaction: read the before-image, write the change, record both. Split across
     * two, a crash in between would leave the data changed with no record of the previous
     * value, and the correction would be irreversible.
     */
    @Transactional
    public Map<String, Object> apply(Long userId, long entryId) {
        Map<String, Object> e = requireEntry(entryId);
        String refusal = ManualDataValidator.transitionRefusal(str(e.get("status"), ""), "IMPORTED");
        if (refusal != null) throw new IllegalStateException(refusal);

        if (!"TECHNICAL".equals(str(e.get("data_category"), ""))) {
            // Fundamental application needs the point-in-time fundamentals model, which does
            // not exist yet. Refusing plainly beats pretending to have written something.
            throw new IllegalStateException(
                "Fundamental entries cannot be applied yet: the point-in-time fundamentals "
              + "tables (publication date, consolidated/standalone, restatement history) are "
              + "not built. The entry stays APPROVED and will apply once they are.");
        }

        String symbol = upper(str(e.get("symbol"), ""));
        String tradeDate = str(e.get("trade_date"), "");
        String mode = candleMode(str(e.get("timeframe"), "1d"));
        if (symbol.isEmpty() || tradeDate.isEmpty()) {
            throw new IllegalStateException("This entry has no symbol or trading date to apply to.");
        }

        Map<String, Object> proposed = fromJson(str(e.get("proposed_values"), "{}"));
        Map<String, Object> changes = new LinkedHashMap<>();
        for (String col : TECHNICAL_FIELDS) {
            Object v = proposed.get(col);
            // The template speaks the user's language; the table has its own column names.
            if (v == null && col.equals("prev_close"))      v = proposed.get("previous_close");
            if (v == null && col.equals("delivery_volume")) v = proposed.get("delivery_quantity");
            if (v == null && col.equals("delivery_pct"))    v = proposed.get("delivery_percentage");
            Double d = ManualDataValidator.asDouble(v);
            if (d != null) changes.put(col, d);
        }
        if (changes.isEmpty()) {
            throw new IllegalStateException("This entry proposes no values that can be applied.");
        }

        @SuppressWarnings("unchecked")
        List<Object[]> existing = em.createNativeQuery(
            "SELECT id, open, high, low, close, prev_close, vwap, volume, turnover,"
          + "       delivery_volume, delivery_pct, broker_name, source"
          + " FROM broker_market_candles"
          + " WHERE upper(coalesce(symbol,'')) = ?1 AND trade_date = ?2 AND UPPER(COALESCE(candle_mode,'')) = ?3"
          + " ORDER BY id")
            .setParameter(1, symbol).setParameter(2, tradeDate).setParameter(3, mode)
            .getResultList();

        String kind = str(e.get("entry_kind"), "CORRECTION");
        Map<String, Object> before = new LinkedHashMap<>();
        int affected;

        if ("NEW_RECORD".equals(kind)) {
            if (!existing.isEmpty()) {
                // Refused rather than inserted: a second row for the same session would be
                // seen alongside the first by every reader, not instead of it.
                throw new IllegalStateException(
                    "A " + mode + " record already exists for " + symbol + " on " + tradeDate
                  + ". Use a CORRECTION so the existing row is updated instead of a second row "
                  + "being created beside it.");
            }
            affected = insertManualCandle(e, symbol, tradeDate, mode, changes);
            before.put("existed", false);
        } else {
            if (existing.isEmpty()) {
                throw new IllegalStateException(
                    "No " + mode + " record exists for " + symbol + " on " + tradeDate
                  + " to correct. Use entry kind NEW_RECORD to add one.");
            }
            if (existing.size() > 1) {
                // Never guess which of several rows was meant.
                throw new IllegalStateException(
                    existing.size() + " " + mode + " records exist for " + symbol + " on "
                  + tradeDate + ". This is itself a data-quality problem; resolve the duplicates "
                  + "before correcting, so the correction is not applied to an arbitrary one.");
            }
            Object[] row = existing.get(0);
            String[] names = {"id", "open", "high", "low", "close", "prev_close", "vwap",
                              "volume", "turnover", "delivery_volume", "delivery_pct",
                              "broker_name", "source"};
            for (int i = 0; i < names.length && i < row.length; i++) before.put(names[i], row[i]);

            StringBuilder sql = new StringBuilder("UPDATE broker_market_candles SET ");
            List<Object> params = new ArrayList<>();
            int p = 1;
            for (Map.Entry<String, Object> c : changes.entrySet()) {
                if (p > 1) sql.append(", ");
                sql.append(c.getKey()).append(" = ?").append(p++);
                params.add(c.getValue());
            }
            sql.append(", updated_at = CURRENT_TIMESTAMP WHERE id = ?").append(p);
            params.add(((Number) row[0]).longValue());

            var q = em.createNativeQuery(sql.toString());
            for (int i = 0; i < params.size(); i++) q.setParameter(i + 1, params.get(i));
            affected = q.executeUpdate();
            if (affected != 1) {
                throw new IllegalStateException(
                    "The correction matched " + affected + " rows instead of exactly one and was "
                  + "rolled back.");
            }
        }

        em.createNativeQuery(
            "UPDATE dw_manual_entry SET status='IMPORTED', imported_by=?2,"
          + " imported_at=CURRENT_TIMESTAMP, original_values=?3, updated_at=CURRENT_TIMESTAMP"
          + " WHERE id=?1")
            .setParameter(1, entryId).setParameter(2, userId).setParameter(3, toJson(before))
            .executeUpdate();

        log.info("[Manual] Entry {} applied to {} {} {} ({} field(s), {} row(s))",
                 e.get("entry_code"), symbol, tradeDate, mode, changes.size(), affected);
        Map<String, Object> out = byId(entryId);
        if (out != null) {
            out.put("applied_fields", changes.keySet());
            out.put("rows_affected", affected);
        }
        return out;
    }

    /**
     * Put back what an applied entry overwrote.
     *
     * <p>Restores from the before-image rather than from anything recomputed, so a reversal
     * returns the record to exactly the state it was in - including values that were themselves
     * wrong, which is the honest outcome: reversing a correction is not the same as fixing the
     * data again.
     */
    @Transactional
    public Map<String, Object> reverse(Long userId, long entryId, String remarks) {
        Map<String, Object> e = requireEntry(entryId);
        String refusal = ManualDataValidator.transitionRefusal(str(e.get("status"), ""), "REVERSED");
        if (refusal != null) throw new IllegalStateException(refusal);

        Map<String, Object> before = fromJson(str(e.get("original_values"), "{}"));
        if (before.isEmpty()) {
            throw new IllegalStateException(
                "No before-image was recorded for this entry, so there is nothing to restore. "
              + "Reversing would mean guessing at the previous values.");
        }
        // "existed" is only written when the entry CREATED the record, so its presence is
        // exactly the signal that reversing would mean removing market data rather than
        // restoring a previous value.
        if (before.containsKey("existed")) {
            throw new IllegalStateException(
                "This entry created a record that did not exist before. Removing market data is "
              + "a deletion, not a reversal - raise it as a data-quality issue so the removal is "
              + "reviewed on its own terms.");
        }
        Object id = before.get("id");
        if (!(id instanceof Number n)) {
            throw new IllegalStateException("The before-image does not identify the row it came from.");
        }
        StringBuilder sql = new StringBuilder("UPDATE broker_market_candles SET ");
        List<Object> params = new ArrayList<>();
        int p = 1;
        for (String col : TECHNICAL_FIELDS) {
            if (!before.containsKey(col)) continue;
            if (p > 1) sql.append(", ");
            sql.append(col).append(" = ?").append(p++);
            params.add(ManualDataValidator.asDouble(before.get(col)));
        }
        if (p == 1) throw new IllegalStateException("The before-image holds no values to restore.");
        sql.append(", updated_at = CURRENT_TIMESTAMP WHERE id = ?").append(p);
        params.add(n.longValue());

        var q = em.createNativeQuery(sql.toString());
        for (int i = 0; i < params.size(); i++) q.setParameter(i + 1, params.get(i));
        int affected = q.executeUpdate();

        em.createNativeQuery(
            "UPDATE dw_manual_entry SET status='REVERSED', reversed_by=?2,"
          + " reversed_at=CURRENT_TIMESTAMP, approval_remarks=COALESCE(?3, approval_remarks),"
          + " updated_at=CURRENT_TIMESTAMP WHERE id=?1")
            .setParameter(1, entryId).setParameter(2, userId).setParameter(3, remarks)
            .executeUpdate();

        Map<String, Object> out = byId(entryId);
        if (out != null) out.put("rows_restored", affected);
        return out;
    }

    private int insertManualCandle(Map<String, Object> e, String symbol, String tradeDate,
                                   String mode, Map<String, Object> changes) {
        // Matches the convention real rows use: interval_key 0 and candle_time <date>T00:00:00
        // for DAILY. broker_name 'manual' marks its provenance, and source MANUAL_ENTRY means
        // the same-source volume averaging can tell it apart from a broker feed.
        return em.createNativeQuery(
            "INSERT INTO broker_market_candles (broker_name, broker_security_id, exchange,"
          + " exchange_segment, segment, instrument_type, symbol, candle_mode, interval_key,"
          + " candle_time, trade_date, data_type, source, source_job_type,"
          + " open, high, low, close, prev_close, vwap, volume, turnover,"
          + " delivery_volume, delivery_pct, created_at, updated_at)"
          + " VALUES ('manual', ?1, ?2, ?3, 'EQUITY', 'EQUITY', ?4, ?5, 0, ?6, ?7,"
          + "         'Manual Entry', 'MANUAL_ENTRY', 'dw_manual_entry',"
          + "         ?8,?9,?10,?11,?12,?13,?14,?15,?16,?17, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)")
            .setParameter(1, str(e.get("instrument_id"), symbol))
            .setParameter(2, upper(str(e.get("exchange"), "NSE")))
            .setParameter(3, upper(str(e.get("exchange"), "NSE")) + "_EQ")
            .setParameter(4, symbol)
            .setParameter(5, mode)
            .setParameter(6, tradeDate + "T00:00:00")
            .setParameter(7, tradeDate)
            .setParameter(8, changes.get("open"))
            .setParameter(9, changes.get("high"))
            .setParameter(10, changes.get("low"))
            .setParameter(11, changes.get("close"))
            .setParameter(12, changes.get("prev_close"))
            .setParameter(13, changes.get("vwap"))
            .setParameter(14, changes.get("volume"))
            .setParameter(15, changes.get("turnover"))
            .setParameter(16, changes.get("delivery_volume"))
            .setParameter(17, changes.get("delivery_pct"))
            .executeUpdate();
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Bulk upload
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Parse and validate a delimited upload, returning the preview before anything is committed.
     *
     * <p>Every row is recorded as a DRAFT entry carrying its own row number from the user's
     * file, so a validation error can name the line they need to fix rather than an internal id
     * they have never seen. Nothing is applied here: the batch has to be submitted and approved
     * like any other manual change.
     */
    @Transactional
    public Map<String, Object> uploadBatch(Long userId, Long institutionId, String category,
                                           String dataType, String exchange, String fileName,
                                           String content) {
        boolean technical = !"FUNDAMENTAL".equals(upper(category));
        List<String> template = technical ? TECHNICAL_TEMPLATE : FUNDAMENTAL_TEMPLATE;

        List<String> lines = new ArrayList<>();
        for (String raw : (content == null ? "" : content).split("\\r?\\n")) {
            if (!raw.trim().isEmpty()) lines.add(raw);
        }
        if (lines.isEmpty()) {
            throw new IllegalArgumentException("The uploaded file is empty.");
        }

        List<String> header = splitCsv(lines.get(0));
        List<String> headerKeys = header.stream()
            .map(h -> h.trim().toLowerCase(Locale.ROOT).replace(' ', '_')).toList();
        List<String> unknown = headerKeys.stream().filter(h -> !template.contains(h)).toList();
        List<String> missing = template.stream()
            .filter(t -> !headerKeys.contains(t)).toList();

        String batchCode = nextCode("BAT");
        Long batchId = ((Number) em.createNativeQuery(
            "INSERT INTO dw_manual_batch (batch_code, institution_id, created_by, data_category,"
          + " data_type, exchange, file_name, file_format, total_rows, status, message)"
          + " VALUES (?1,?2,?3,?4,?5,?6,?7,'CSV',?8,'UPLOADED',?9) RETURNING id")
            .setParameter(1, batchCode)
            .setParameter(2, institutionId)
            .setParameter(3, userId)
            .setParameter(4, upper(category))
            .setParameter(5, upper(dataType))
            .setParameter(6, upper(str(exchange, "NSE")))
            .setParameter(7, fileName)
            .setParameter(8, lines.size() - 1)
            .setParameter(9, unknown.isEmpty() ? null
                : "Columns not in the template were ignored: " + String.join(", ", unknown))
            .getSingleResult()).longValue();

        int valid = 0, invalid = 0, existing = 0, duplicate = 0;
        List<Map<String, Object>> rowReports = new ArrayList<>();
        java.util.Set<String> seenInFile = new java.util.HashSet<>();

        for (int i = 1; i < lines.size(); i++) {
            int fileRow = i + 1;              // 1-based, counting the header, as the user sees it
            List<String> cells = splitCsv(lines.get(i));
            Map<String, Object> row = new LinkedHashMap<>();
            for (int c = 0; c < headerKeys.size(); c++) {
                row.put(headerKeys.get(c), c < cells.size() ? cells.get(c) : "");
            }
            row.put("dataCategory", upper(category));
            row.put("dataType", upper(dataType));
            if (!row.containsKey("exchange") || str(row.get("exchange"), "").isEmpty()) {
                row.put("exchange", upper(str(exchange, "NSE")));
            }
            // A missing session is a NEW_RECORD, a stored one a CORRECTION (Task 6, R8). Every row
            // used to be CORRECTION, so a session missing from the data could not be added by file:
            // apply() refused it with "No record exists ... to correct". The lookup runs before the
            // entry is saved, and a failed lookup stops the whole upload (see recordExists).
            Boolean exists = technical && canLookUp(row) ? recordExists(row) : null;
            row.put("entryKind", entryKindFor(technical, exists));
            row.put("batchId", batchId);
            row.put("rowNumber", fileRow);

            // Duplicate WITHIN the file. Two rows proposing different closes for one session
            // cannot both be right, and importing both would apply them in an arbitrary order.
            String key = upper(str(row.get("symbol"), "")) + "|"
                       + str(row.get("trade_date"), str(row.get("period_label"), "")) + "|"
                       + str(row.get("timeframe"), "");
            boolean dupInFile = !seenInFile.add(key);

            Map<String, Object> created = createEntry(userId, institutionId, row);
            boolean rowValid = created != null && Boolean.TRUE.equals(created.get("validation_valid"));
            if (dupInFile) {
                duplicate++;
                markRowInvalid(created, "This file already contains a row for " + key
                    + " at an earlier line; only one row per session can be imported.");
                rowValid = false;
            }
            if (rowValid) valid++; else invalid++;

            if (technical && rowValid && Boolean.TRUE.equals(exists)) existing++;

            Map<String, Object> rep = new LinkedHashMap<>();
            rep.put("row_number", fileRow);
            rep.put("symbol", row.get("symbol"));
            rep.put("entry_code", created == null ? null : created.get("entry_code"));
            rep.put("valid", rowValid);
            rep.put("entry_kind", row.get("entryKind"));
            rep.put("duplicate_in_file", dupInFile);
            rep.put("errors", created == null ? null : created.get("validation_errors"));
            rowReports.add(rep);
        }

        em.createNativeQuery(
            "UPDATE dw_manual_batch SET new_rows=?2, existing_rows=?3, duplicate_rows=?4,"
          + " invalid_rows=?5, status='VALIDATED', updated_at=CURRENT_TIMESTAMP WHERE id=?1")
            .setParameter(1, batchId)
            .setParameter(2, Math.max(0, valid - existing))
            .setParameter(3, existing)
            .setParameter(4, duplicate)
            .setParameter(5, invalid)
            .executeUpdate();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("batch_id", batchId);
        out.put("batch_code", batchCode);
        out.put("total_rows", lines.size() - 1);
        out.put("valid_rows", valid);
        out.put("invalid_rows", invalid);
        out.put("existing_rows", existing);
        out.put("duplicate_rows", duplicate);
        out.put("new_rows", Math.max(0, valid - existing));
        out.put("unknown_columns", unknown);
        out.put("missing_columns", missing);
        out.put("rows", rowReports);
        out.put("message", "Nothing has been imported. Review the rows, then submit the batch "
                         + "for approval.");
        return out;
    }

    private void markRowInvalid(Map<String, Object> created, String extra) {
        if (created == null || !(created.get("id") instanceof Number n)) return;
        em.createNativeQuery(
            "UPDATE dw_manual_entry SET validation_status='INVALID',"
          + " validation_errors = CASE WHEN COALESCE(validation_errors,'')=''"
          + "   THEN ?2 ELSE validation_errors || '; ' || ?2 END,"
          + " updated_at=CURRENT_TIMESTAMP WHERE id=?1")
            .setParameter(1, n.longValue()).setParameter(2, extra).executeUpdate();
    }

    /** NEW_RECORD when no candle is stored for the row's session, else CORRECTION (Task 6). */
    static String entryKindFor(boolean technical, Boolean exists) {
        if (!technical) return "CORRECTION";
        return Boolean.FALSE.equals(exists) ? "NEW_RECORD" : "CORRECTION";
    }

    /** A row whose symbol and date can be looked up; anything else fails validation anyway. */
    static boolean canLookUp(Map<String, Object> row) {
        return !str(row.get("symbol"), "").isEmpty()
            && str(row.get("trade_date"), "").matches("\\d{4}-\\d{2}-\\d{2}");
    }

    /**
     * Is a candle stored for this row's session?
     *
     * <p>A failed lookup used to answer "no", which counted a stored session as new. It now stops
     * the upload: the batch is rolled back and the user is told why, rather than drafting rows
     * whose kind was guessed (Task 6).
     */
    boolean recordExists(Map<String, Object> row) {
        try {
            Object n = em.createNativeQuery(
                "SELECT count(*) FROM broker_market_candles"
              + " WHERE upper(coalesce(symbol,'')) = ?1 AND trade_date = ?2"
              + "   AND UPPER(COALESCE(candle_mode,'')) = ?3")
                .setParameter(1, upper(str(row.get("symbol"), "")))
                .setParameter(2, str(row.get("trade_date"), ""))
                .setParameter(3, candleMode(str(row.get("timeframe"), "1d")))
                .getSingleResult();
            return ((Number) n).longValue() > 0;
        } catch (Exception e) {
            throw new IllegalStateException("Could not check whether " + upper(str(row.get("symbol"), ""))
                + " on " + str(row.get("trade_date"), "") + " is already stored, so the upload was stopped and "
                + "nothing was saved. Try again; if it repeats, the database may be unavailable.", e);
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Batch actions (Task 6, R8 / MU-5): one action for every valid row of an upload
    // ═══════════════════════════════════════════════════════════════════════════

    /** Submit every valid draft of a batch. Invalid rows stay as drafts with their reasons. */
    @Transactional
    public Map<String, Object> submitBatch(Long userId, long batchId) {
        Map<String, Object> batch = requireBatch(batchId);
        List<Long> drafts = batchEntryIds(batchId, "DRAFT", true);
        if (drafts.isEmpty()) {
            throw new IllegalStateException("Batch " + batch.get("batch_code") + " has no valid draft rows to submit.");
        }
        int submitted = 0;
        for (Long id : drafts) { submit(userId, id); submitted++; }
        int leftInvalid = batchEntryIds(batchId, "DRAFT", false).size();
        em.createNativeQuery(
            "UPDATE dw_manual_batch SET status='SUBMITTED', submitted_by=?2, submitted_at=CURRENT_TIMESTAMP,"
          + " updated_at=CURRENT_TIMESTAMP WHERE id=?1")
            .setParameter(1, batchId).setParameter(2, userId).executeUpdate();
        Map<String, Object> out = batchSummary(batchId);
        out.put("submitted_rows", submitted);
        out.put("invalid_rows_left_as_drafts", leftInvalid);
        return out;
    }

    /**
     * Approve or reject every submitted row of a batch. The person who uploaded the batch or
     * submitted it cannot approve it: refused here, on the server, even for Super Admin (MU-6).
     */
    @Transactional
    public Map<String, Object> reviewBatch(Long approverId, long batchId, boolean approve, String remarks) {
        Map<String, Object> batch = requireBatch(batchId);
        if (approve) {
            String mc = ManualDataValidator.makerCheckerRefusal(true,
                longOrNull(batch.get("created_by")), longOrNull(batch.get("submitted_by")), approverId);
            if (mc != null) throw new IllegalStateException(mc.replace("this change", "this batch"));
        }
        List<Long> submitted = batchEntryIds(batchId, "SUBMITTED", true);
        if (submitted.isEmpty()) {
            throw new IllegalStateException("Batch " + batch.get("batch_code") + " has no submitted rows to review.");
        }
        int done = 0;
        for (Long id : submitted) { review(approverId, id, approve, remarks); done++; }
        em.createNativeQuery(
            "UPDATE dw_manual_batch SET status=?3, reviewed_by=?2, reviewed_at=CURRENT_TIMESTAMP,"
          + " updated_at=CURRENT_TIMESTAMP WHERE id=?1")
            .setParameter(1, batchId).setParameter(2, approverId).setParameter(3, approve ? "APPROVED" : "REJECTED")
            .executeUpdate();
        Map<String, Object> out = batchSummary(batchId);
        out.put(approve ? "approved_rows" : "rejected_rows", done);
        return out;
    }

    /**
     * Apply every approved row of a batch. A row that is refused (for example, a new session that
     * someone has stored meanwhile) is reported with its line number and stays APPROVED; the
     * other rows are applied.
     */
    @Transactional
    public Map<String, Object> applyBatch(Long userId, long batchId) {
        Map<String, Object> batch = requireBatch(batchId);
        List<Long> approved = batchEntryIds(batchId, "APPROVED", true);
        if (approved.isEmpty()) {
            throw new IllegalStateException("Batch " + batch.get("batch_code") + " has no approved rows to apply.");
        }
        int applied = 0;
        List<Map<String, Object>> refused = new ArrayList<>();
        for (Long id : approved) {
            try {
                apply(userId, id);
                applied++;
            } catch (IllegalStateException | IllegalArgumentException ex) {
                Map<String, Object> e = byId(id);
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("row_number", e == null ? null : e.get("row_number"));
                r.put("symbol", e == null ? null : e.get("symbol"));
                r.put("reason", ex.getMessage());
                refused.add(r);
            }
        }
        em.createNativeQuery(
            "UPDATE dw_manual_batch SET status=?3, applied_by=?2, applied_at=CURRENT_TIMESTAMP,"
          + " imported_rows=COALESCE(imported_rows,0)+?4, updated_at=CURRENT_TIMESTAMP WHERE id=?1")
            .setParameter(1, batchId).setParameter(2, userId)
            .setParameter(3, refused.isEmpty() ? "IMPORTED" : (applied > 0 ? "PARTIALLY_IMPORTED" : "APPROVED"))
            .setParameter(4, applied)
            .executeUpdate();
        Map<String, Object> out = batchSummary(batchId);
        out.put("applied_rows", applied);
        out.put("refused_rows", refused);
        return out;
    }

    @SuppressWarnings("unchecked")
    private List<Long> batchEntryIds(long batchId, String status, boolean valid) {
        List<Object> ids = em.createNativeQuery(
            "SELECT id FROM dw_manual_entry WHERE batch_id = ?1 AND status = ?2"
          + " AND (validation_status = 'VALID') = ?3 ORDER BY row_number, id")
            .setParameter(1, batchId).setParameter(2, status).setParameter(3, valid).getResultList();
        List<Long> out = new ArrayList<>(ids.size());
        for (Object o : ids) out.add(((Number) o).longValue());
        return out;
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> batchSummary(long batchId) {
        List<Object[]> rows = em.createNativeQuery(
            "SELECT id, batch_code, created_by, submitted_by, reviewed_by, applied_by, status,"
          + " total_rows, new_rows, existing_rows, duplicate_rows, invalid_rows, imported_rows"
          + " FROM dw_manual_batch WHERE id = ?1")
            .setParameter(1, batchId).getResultList();
        if (rows.isEmpty()) return null;
        Object[] r = rows.get(0);
        String[] names = {"id", "batch_code", "created_by", "submitted_by", "reviewed_by", "applied_by", "status",
                          "total_rows", "new_rows", "existing_rows", "duplicate_rows", "invalid_rows", "imported_rows"};
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < names.length && i < r.length; i++) out.put(names[i], r[i]);
        return out;
    }

    private Map<String, Object> requireBatch(long batchId) {
        Map<String, Object> b = batchSummary(batchId);
        if (b == null) throw new IllegalArgumentException("No manual upload batch with id " + batchId + ".");
        return b;
    }

    /** The CSV template for a data type, header only. */
    public String template(String category) {
        List<String> cols = "FUNDAMENTAL".equals(upper(category))
            ? FUNDAMENTAL_TEMPLATE : TECHNICAL_TEMPLATE;
        return String.join(",", cols) + "\n";
    }

    /**
     * Split one CSV line, honouring quoted fields.
     *
     * <p>Hand-rolled rather than split(","), because a quoted company name containing a comma
     * would otherwise shift every column after it and the row would fail validation for a
     * reason that has nothing to do with the data.
     */
    static List<String> splitCsv(String line) {
        List<String> out = new ArrayList<>();
        if (line == null) return out;
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') { cur.append('"'); i++; }
                    else quoted = false;
                } else cur.append(c);
            } else if (c == '"') {
                quoted = true;
            } else if (c == ',') {
                out.add(cur.toString().trim());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        out.add(cur.toString().trim());
        // A UTF-8 BOM on the first cell is invisible and makes the first header unmatchable.
        if (!out.isEmpty()) out.set(0, out.get(0).replace("﻿", ""));
        return out;
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Reads
    // ═══════════════════════════════════════════════════════════════════════════

    @SuppressWarnings("unchecked")
    public Map<String, Object> list(Long institutionId, String status, String category,
                                    String symbol, Long batchId, int page, int size) {
        StringBuilder where = new StringBuilder(
            " WHERE (CAST(?1 AS BIGINT) IS NULL OR institution_id = CAST(?1 AS BIGINT))");
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            where.append(" AND status = '").append(sqlSafe(upper(status))).append("'");
        }
        if (category != null && !category.isBlank() && !"ALL".equalsIgnoreCase(category)) {
            where.append(" AND data_category = '").append(sqlSafe(upper(category))).append("'");
        }
        if (symbol != null && !symbol.isBlank()) {
            where.append(" AND symbol = '").append(sqlSafe(upper(symbol))).append("'");
        }
        if (batchId != null) where.append(" AND batch_id = ").append(batchId);

        int p = Math.max(1, page);
        int s = size <= 0 ? 25 : Math.min(size, 200);
        Object total = em.createNativeQuery("SELECT count(*) FROM dw_manual_entry" + where)
            .setParameter(1, institutionId).getSingleResult();
        List<Object[]> rows = em.createNativeQuery(
            "SELECT " + COLUMNS + " FROM dw_manual_entry" + where + " ORDER BY id DESC")
            .setParameter(1, institutionId)
            .setFirstResult((p - 1) * s).setMaxResults(s).getResultList();

        List<Map<String, Object>> items = new ArrayList<>(rows.size());
        for (Object[] r : rows) items.add(toMap(r));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("page", p); out.put("size", s);
        out.put("total", ((Number) total).longValue());
        out.put("entries", items);
        return out;
    }

    /** The section 10G dashboard: counts by status, plus what is waiting for a human. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> dashboard(Long institutionId) {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> byStatus = new LinkedHashMap<>();
        try {
            List<Object[]> rows = em.createNativeQuery(
                "SELECT status, count(*) FROM dw_manual_entry"
              + " WHERE (CAST(?1 AS BIGINT) IS NULL OR institution_id = CAST(?1 AS BIGINT))"
              + " GROUP BY status")
                .setParameter(1, institutionId).getResultList();
            for (Object[] r : rows) byStatus.put(String.valueOf(r[0]), ((Number) r[1]).longValue());

            Object unverified = em.createNativeQuery(
                "SELECT count(*) FROM dw_manual_entry"
              + " WHERE (CAST(?1 AS BIGINT) IS NULL OR institution_id = CAST(?1 AS BIGINT))"
              + "   AND verification_status = 'UNVERIFIED' AND status = 'IMPORTED'")
                .setParameter(1, institutionId).getSingleResult();
            out.put("imported_but_unverified", ((Number) unverified).longValue());
        } catch (Exception e) {
            log.warn("[Manual] Dashboard read failed: {}", e.getMessage());
        }
        out.put("by_status", byStatus);
        long pending = num(byStatus.get("SUBMITTED")) + num(byStatus.get("PENDING_REVIEW"));
        out.put("pending_approval", pending);
        out.put("total_entries", byStatus.values().stream()
            .mapToLong(v -> v instanceof Number n ? n.longValue() : 0).sum());
        return out;
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Plumbing
    // ═══════════════════════════════════════════════════════════════════════════

    /** Trading days for the validator's calendar check, or null when none are loaded. */
    private List<String> tradingDays() {
        try {
            @SuppressWarnings("unchecked")
            List<Object> rows = em.createNativeQuery(
                "SELECT DISTINCT trade_date FROM broker_market_candles"
              + " WHERE UPPER(COALESCE(candle_mode,'')) = 'DAILY' AND trade_date IS NOT NULL"
              + " ORDER BY trade_date DESC").setMaxResults(800).getResultList();
            List<String> out = new ArrayList<>(rows.size());
            for (Object o : rows) if (o != null) out.add(String.valueOf(o));
            // Null, not an empty list, when nothing is stored: the validator treats null as
            // "no calendar" and warns, where an empty list would mean "no day is valid".
            return out.isEmpty() ? null : out;
        } catch (Exception e) {
            log.debug("[Manual] Trading-day lookup failed, calendar check will warn: {}", e.getMessage());
            return null;
        }
    }

    private static String candleMode(String timeframe) {
        String t = upper(timeframe == null ? "" : timeframe);
        if (t.startsWith("1D") || t.equals("DAILY") || t.equals("D")) return "DAILY";
        if (t.startsWith("1W") || t.equals("WEEKLY")) return "WEEKLY";
        if (t.startsWith("1MO") || t.equals("MONTHLY")) return "MONTHLY";
        if (t.isEmpty()) return "DAILY";
        return "INTRADAY";
    }

    private String nextCode(String prefix) {
        String stamp = LocalDateTime.now().format(CODE_STAMP);
        String table = "BAT".equals(prefix) ? "dw_manual_batch" : "dw_manual_entry";
        String col = "BAT".equals(prefix) ? "batch_code" : "entry_code";
        for (int i = 1; i <= 999; i++) {
            String candidate = prefix + "-" + stamp + "-" + String.format("%03d", i);
            Object n = em.createNativeQuery(
                "SELECT count(*) FROM " + table + " WHERE " + col + " = ?1")
                .setParameter(1, candidate).getSingleResult();
            if (((Number) n).longValue() == 0) return candidate;
        }
        return prefix + "-" + stamp + "-" + (System.nanoTime() % 100000);
    }

    private Map<String, Object> requireEntry(long id) {
        Map<String, Object> e = byId(id);
        if (e == null) throw new IllegalArgumentException("No manual entry with id " + id + ".");
        return e;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> byId(long id) {
        List<Object[]> rows = em.createNativeQuery(
            "SELECT " + COLUMNS + " FROM dw_manual_entry WHERE id = ?1")
            .setParameter(1, id).getResultList();
        return rows.isEmpty() ? null : toMap(rows.get(0));
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> byCode(String code) {
        List<Object[]> rows = em.createNativeQuery(
            "SELECT " + COLUMNS + " FROM dw_manual_entry WHERE entry_code = ?1")
            .setParameter(1, code).getResultList();
        return rows.isEmpty() ? null : toMap(rows.get(0));
    }

    private static final String COLUMNS =
        "id, entry_code, institution_id, data_category, data_type, entry_kind, exchange, symbol,"
      + " instrument_id, trade_date, timeframe, financial_year, period_label, publication_date,"
      + " statement_basis, proposed_values, original_values, reason_for_change, source_name,"
      + " source_type, reference_document, document_path, source_date, remarks,"
      + " verification_status, validation_status, validation_errors, status,"
      + " requires_maker_checker, created_by, submitted_by, reviewed_by, imported_by,"
      + " reversed_by, created_at, submitted_at, reviewed_at, imported_at, reversed_at,"
      + " updated_at, approval_remarks, batch_id, row_number, operation_id";

    private static final String[] KEYS = {
        "id", "entry_code", "institution_id", "data_category", "data_type", "entry_kind",
        "exchange", "symbol", "instrument_id", "trade_date", "timeframe", "financial_year",
        "period_label", "publication_date", "statement_basis", "proposed_values",
        "original_values", "reason_for_change", "source_name", "source_type",
        "reference_document", "document_path", "source_date", "remarks", "verification_status",
        "validation_status", "validation_errors", "status", "requires_maker_checker",
        "created_by", "submitted_by", "reviewed_by", "imported_by", "reversed_by", "created_at",
        "submitted_at", "reviewed_at", "imported_at", "reversed_at", "updated_at",
        "approval_remarks", "batch_id", "row_number", "operation_id"
    };

    private static Map<String, Object> toMap(Object[] r) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < KEYS.length && i < r.length; i++) {
            Object v = r[i];
            m.put(KEYS[i], v instanceof java.sql.Timestamp t ? t.toString() : v);
        }
        return m;
    }

    private static Map<String, Object> pick(Map<String, Object> src, List<String> keys) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String k : keys) {
            Object v = src.get(k);
            if (v != null && !String.valueOf(v).trim().isEmpty()) out.put(k, v);
        }
        return out;
    }

    private static String toJson(Map<String, Object> m) {
        try {
            return JSON.writeValueAsString(m);
        } catch (Exception e) {
            return "{}";
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> fromJson(String s) {
        try {
            if (s == null || s.isBlank()) return new LinkedHashMap<>();
            return JSON.readValue(s, Map.class);
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    /** Only ever applied to values this class itself produced (upper-cased enum-like tokens). */
    private static String sqlSafe(String s) {
        return s == null ? "" : s.replaceAll("[^A-Za-z0-9_]", "");
    }

    private static String str(Object o, String dflt) {
        if (o == null) return dflt;
        String s = String.valueOf(o).trim();
        return s.isEmpty() ? dflt : s;
    }

    private static String upper(String s) {
        return s == null ? null : s.trim().toUpperCase(Locale.ROOT);
    }

    private static Integer intOrNull(Object o) { return o instanceof Number n ? n.intValue() : null; }
    private static Long longOrNull(Object o) { return o instanceof Number n ? n.longValue() : null; }
    private static int intOf(Object o) { return o instanceof Number n ? n.intValue() : 0; }
    private static long num(Object o) { return o instanceof Number n ? n.longValue() : 0L; }
}
