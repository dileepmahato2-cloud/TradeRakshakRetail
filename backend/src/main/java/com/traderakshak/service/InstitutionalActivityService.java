package com.traderakshak.service;

import jakarta.persistence.EntityManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * FII and DII activity: daily flows, derivatives, history and manual correction.
 *
 * <p>Reads through {@code v_institutional_activity}, which resolves the SMALLINT codes to
 * labels and computes {@code net_investment} rather than storing it. Writes go to the base
 * table, so the codes stay 2 bytes on disk and the descriptions stay in one place.
 *
 * <p>Every write is an upsert on (trade_date, category, segment, instrument category). That is
 * what makes a daily re-fetch idempotent - re-running a day corrects that day and touches no
 * other - and it is enforced by a unique index rather than by remembering to check first.
 *
 * <p>A correction does not overwrite silently. The previous value of each changed figure is
 * written to {@code institutional_activity_revision} - the field, its old value and its new
 * value, not a second copy of the row - so a restatement can be traced without the table
 * doubling in size for a handful of corrected numbers.
 */
@Service
public class InstitutionalActivityService {

    private static final Logger log = LoggerFactory.getLogger(InstitutionalActivityService.class);

    public static final int FII = 1, DII = 2;
    public static final int CASH = 1, DERIVATIVES = 2;

    /** Figures that can be restated, and are therefore worth an audit row when they change. */
    private static final List<String> REVISABLE =
        List.of("gross_purchase", "gross_sales", "source_net",
                "contracts_bought", "contracts_sold", "open_interest_value");

    private final EntityManager em;

    public InstitutionalActivityService(EntityManager em) {
        this.em = em;
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Unit conversion - done once, on the way in
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Convert a published figure to rupee crore.
     *
     * <p>Standardising on write rather than on read means every stored row is directly
     * comparable and no chart has to know what unit a source used. The original unit is kept
     * on the row so a figure can still be traced back to what was published.
     *
     * @param unit 1 crore (as published), 2 lakh, 3 rupees
     */
    static BigDecimal toCrore(BigDecimal value, int unit) {
        if (value == null) return null;
        switch (unit) {
            case 2:  return value.divide(BigDecimal.valueOf(100), 2, java.math.RoundingMode.HALF_UP);
            case 3:  return value.divide(BigDecimal.valueOf(10_000_000L), 2, java.math.RoundingMode.HALF_UP);
            default: return value.setScale(2, java.math.RoundingMode.HALF_UP);
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Writing
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Record or correct one day's figures.
     *
     * <p>Idempotent by the unique key. Where a row already exists, each changed figure is
     * recorded in the revision table before being overwritten - so re-running a fetch is safe
     * and a genuine restatement leaves a trail.
     *
     * @return what happened, including which fields changed.
     */
    @Transactional
    public Map<String, Object> upsert(Long userId, Map<String, Object> req) {
        String date = str(req.get("tradeDate"), null);
        if (date == null) throw new IllegalArgumentException("A trading date is required.");
        LocalDate.parse(date);   // rejects a malformed date before it reaches the database

        int category = intOr(req.get("institutionCategory"), FII);
        int segment = intOr(req.get("segment"), CASH);
        int instrument = intOr(req.get("instrumentCategory"), segment == DERIVATIVES ? 1 : 0);
        int unit = intOr(req.get("sourceUnit"), 1);
        int source = intOr(req.get("dataSource"), 1);

        if (category != FII && category != DII) {
            throw new IllegalArgumentException("Institution category must be 1 (FII/FPI) or 2 (DII).");
        }
        if (segment == CASH && instrument != 0) {
            throw new IllegalArgumentException(
                "A cash-market row has no instrument category - contracts and monetary values "
              + "must not be mixed.");
        }
        if (segment == DERIVATIVES && (instrument < 1 || instrument > 4)) {
            throw new IllegalArgumentException(
                "A derivatives row needs an instrument category: 1 index futures, 2 index "
              + "options, 3 stock futures, 4 stock options.");
        }

        BigDecimal purchase = toCrore(dec(req.get("grossPurchase")), unit);
        BigDecimal sales = toCrore(dec(req.get("grossSales")), unit);
        BigDecimal sourceNet = toCrore(dec(req.get("sourceNet")), unit);
        // Stored only when the publication's own net disagrees with its gross figures. Storing
        // it unconditionally would duplicate a value the view already derives.
        if (sourceNet != null && purchase != null && sales != null
                && sourceNet.compareTo(purchase.subtract(sales)) == 0) {
            sourceNet = null;
        }

        Map<String, Object> existing = find(date, category, segment, instrument);
        List<String> changed = new ArrayList<>();

        if (existing != null) {
            long id = num(existing.get("id"));
            Map<String, Object> proposed = new LinkedHashMap<>();
            proposed.put("gross_purchase", purchase);
            proposed.put("gross_sales", sales);
            proposed.put("source_net", sourceNet);
            proposed.put("contracts_bought", lng(req.get("contractsBought")));
            proposed.put("contracts_sold", lng(req.get("contractsSold")));
            proposed.put("open_interest_value", toCrore(dec(req.get("openInterestValue")), unit));

            for (String f : REVISABLE) {
                Object was = existing.get(f);
                Object now = proposed.get(f);
                if (now == null || sameNumber(was, now)) continue;
                changed.add(f);
                em.createNativeQuery(
                    "INSERT INTO institutional_activity_revision"
                  + " (activity_id, field_name, old_value, new_value, reason, changed_by)"
                  + " VALUES (?1,?2,?3,?4,?5,?6)")
                    .setParameter(1, id)
                    .setParameter(2, f)
                    .setParameter(3, was instanceof Number n ? new BigDecimal(n.toString()) : null)
                    .setParameter(4, now instanceof Number n2 ? new BigDecimal(n2.toString()) : null)
                    .setParameter(5, str(req.get("reason"), "Restated by a later publication"))
                    .setParameter(6, userId)
                    .executeUpdate();
            }
        }

        em.createNativeQuery(
            "INSERT INTO institutional_activity (trade_date, institution_category, segment,"
          + " instrument_category, gross_purchase, gross_sales, source_net, contracts_bought,"
          + " contracts_sold, open_interest_value, source_unit, data_source, publication_date,"
          + " verification_status, updated_at)"
          + " VALUES (CAST(?1 AS DATE),?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,"
          + "         CAST(NULLIF(?13,'') AS DATE),?14, CURRENT_TIMESTAMP)"
          + " ON CONFLICT (trade_date, institution_category, segment, instrument_category)"
          + " DO UPDATE SET gross_purchase = EXCLUDED.gross_purchase,"
          + "   gross_sales = EXCLUDED.gross_sales, source_net = EXCLUDED.source_net,"
          + "   contracts_bought = EXCLUDED.contracts_bought,"
          + "   contracts_sold = EXCLUDED.contracts_sold,"
          + "   open_interest_value = EXCLUDED.open_interest_value,"
          + "   source_unit = EXCLUDED.source_unit, data_source = EXCLUDED.data_source,"
          + "   publication_date = EXCLUDED.publication_date,"
          + "   verification_status = EXCLUDED.verification_status,"
          + "   updated_at = CURRENT_TIMESTAMP")
            .setParameter(1, date)
            .setParameter(2, category).setParameter(3, segment).setParameter(4, instrument)
            .setParameter(5, purchase).setParameter(6, sales).setParameter(7, sourceNet)
            .setParameter(8, lng(req.get("contractsBought")))
            .setParameter(9, lng(req.get("contractsSold")))
            .setParameter(10, toCrore(dec(req.get("openInterestValue")), unit))
            .setParameter(11, unit).setParameter(12, source)
            .setParameter(13, str(req.get("publicationDate"), ""))
            // Saving does not make a figure verified - the same rule the manual-data path uses.
            .setParameter(14, intOr(req.get("verificationStatus"), 0))
            .executeUpdate();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("trade_date", date);
        out.put("institution_category", category);
        out.put("segment", segment);
        out.put("instrument_category", instrument);
        out.put("action", existing == null ? "INSERTED" : (changed.isEmpty() ? "UNCHANGED" : "REVISED"));
        out.put("changed_fields", changed);
        return out;
    }

    /**
     * Import many rows, counting what actually changed.
     *
     * <p>The counts matter more than they look: "inserted 0, unchanged 240" is how a daily
     * fetch proves it is not duplicating, and "revised 3" is how a restatement becomes
     * visible instead of silently replacing history.
     */
    @Transactional
    public Map<String, Object> importRows(Long userId, List<Map<String, Object>> rows) {
        int inserted = 0, revised = 0, unchanged = 0, failed = 0;
        List<Map<String, Object>> errors = new ArrayList<>();
        for (int i = 0; i < (rows == null ? 0 : rows.size()); i++) {
            try {
                Map<String, Object> r = upsert(userId, rows.get(i));
                switch (String.valueOf(r.get("action"))) {
                    case "INSERTED" -> inserted++;
                    case "REVISED"  -> revised++;
                    default         -> unchanged++;
                }
            } catch (Exception e) {
                failed++;
                Map<String, Object> err = new LinkedHashMap<>();
                err.put("row", i + 1);
                err.put("error", e.getMessage());
                errors.add(err);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("inserted", inserted);
        out.put("revised", revised);
        out.put("unchanged", unchanged);
        out.put("failed", failed);
        out.put("errors", errors);
        return out;
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Reading
    // ═══════════════════════════════════════════════════════════════════════════

    private static final String VIEW_COLS =
        "id, trade_date, institution_category, institution_label, segment, segment_label,"
      + " instrument_category, instrument_label, gross_purchase, gross_sales, net_investment,"
      + " source_net, net_does_not_reconcile, contracts_bought, contracts_sold,"
      + " open_interest_value, source_unit, source_unit_label, data_source, data_source_label,"
      + " publication_date, verification_status, updated_at";

    private static final String[] VIEW_KEYS = {
        "id", "trade_date", "institution_category", "institution_label", "segment",
        "segment_label", "instrument_category", "instrument_label", "gross_purchase",
        "gross_sales", "net_investment", "source_net", "net_does_not_reconcile",
        "contracts_bought", "contracts_sold", "open_interest_value", "source_unit",
        "source_unit_label", "data_source", "data_source_label", "publication_date",
        "verification_status", "updated_at"
    };

    @SuppressWarnings("unchecked")
    public Map<String, Object> list(String fromDate, String toDate, Integer category,
                                    Integer segment, int page, int size) {
        StringBuilder w = new StringBuilder(" WHERE 1=1");
        if (fromDate != null && !fromDate.isBlank()) w.append(" AND trade_date >= CAST(?1 AS DATE)");
        if (toDate != null && !toDate.isBlank())     w.append(" AND trade_date <= CAST(?2 AS DATE)");
        if (category != null)                         w.append(" AND institution_category = ?3");
        if (segment != null)                          w.append(" AND segment = ?4");

        int p = Math.max(1, page);
        int s = size <= 0 ? 60 : Math.min(size, 500);

        var countQ = em.createNativeQuery("SELECT count(*) FROM v_institutional_activity" + w);
        var listQ = em.createNativeQuery(
            "SELECT " + VIEW_COLS + " FROM v_institutional_activity" + w
          + " ORDER BY trade_date DESC, institution_category, segment, instrument_category");
        for (var q : List.of(countQ, listQ)) {
            if (fromDate != null && !fromDate.isBlank()) q.setParameter(1, fromDate);
            if (toDate != null && !toDate.isBlank())     q.setParameter(2, toDate);
            if (category != null)                        q.setParameter(3, category);
            if (segment != null)                         q.setParameter(4, segment);
        }
        Object total = countQ.getSingleResult();
        List<Object[]> rows = listQ.setFirstResult((p - 1) * s).setMaxResults(s).getResultList();

        List<Map<String, Object>> items = new ArrayList<>(rows.size());
        for (Object[] r : rows) items.add(row(r));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("page", p); out.put("size", s);
        out.put("total", ((Number) total).longValue());
        out.put("rows", items);
        return out;
    }

    /** The dashboard: latest flows, trends and what is missing. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> dashboard() {
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            Object latest = em.createNativeQuery(
                "SELECT MAX(trade_date)::text FROM institutional_activity WHERE segment = 1")
                .getResultList().stream().findFirst().orElse(null);
            String latestDate = latest == null ? null : String.valueOf(latest);
            out.put("latest_date", latestDate);

            if (latestDate != null) {
                List<Object[]> rows = em.createNativeQuery(
                    "SELECT institution_category, institution_label, gross_purchase, gross_sales,"
                  + "       net_investment FROM v_institutional_activity"
                  + " WHERE segment = 1 AND trade_date = CAST(?1 AS DATE)")
                    .setParameter(1, latestDate).getResultList();
                List<Map<String, Object>> latestRows = new ArrayList<>();
                java.math.BigDecimal combined = BigDecimal.ZERO;
                for (Object[] r : rows) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("institution_category", r[0]);
                    m.put("institution_label", r[1]);
                    m.put("gross_purchase", r[2]);
                    m.put("gross_sales", r[3]);
                    m.put("net_investment", r[4]);
                    latestRows.add(m);
                    if (r[4] instanceof Number n) combined = combined.add(new BigDecimal(n.toString()));
                }
                out.put("latest_cash", latestRows);
                out.put("combined_net", combined);
            }

            // Cumulative flows, the series the chart draws. Computed in SQL so a long history
            // is not carried into the JVM to be summed.
            List<Object[]> trend = em.createNativeQuery(
                "SELECT trade_date::text, institution_category,"
              + "       SUM(net_investment) OVER (PARTITION BY institution_category"
              + "                                 ORDER BY trade_date) AS cumulative,"
              + "       net_investment"
              + " FROM v_institutional_activity WHERE segment = 1"
              + " ORDER BY trade_date DESC").setMaxResults(180).getResultList();
            List<Map<String, Object>> series = new ArrayList<>();
            for (Object[] r : trend) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("trade_date", r[0]);
                m.put("institution_category", r[1]);
                m.put("cumulative_net", r[2]);
                m.put("net_investment", r[3]);
                series.add(m);
            }
            out.put("trend", series);

            Object unverified = em.createNativeQuery(
                "SELECT count(*) FROM institutional_activity WHERE verification_status = 0")
                .getSingleResult();
            out.put("unverified_rows", ((Number) unverified).longValue());
            Object rows = em.createNativeQuery(
                "SELECT count(*) FROM institutional_activity").getSingleResult();
            out.put("total_rows", ((Number) rows).longValue());
            // Stated so an empty dashboard is not read as "no institutional activity".
            out.put("never_loaded", ((Number) rows).longValue() == 0);
        } catch (Exception e) {
            log.warn("[FII/DII] Dashboard read failed: {}", e.getMessage());
            out.put("never_loaded", true);
        }
        return out;
    }

    /**
     * Trading sessions that have no institutional figures.
     *
     * <p>Measured against sessions the market-data feed actually stored, so a weekend or a
     * holiday is never reported as a missing publication.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> missingSessions(String fromDate) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<String> missing = new ArrayList<>();
        try {
            List<Object> rows = em.createNativeQuery(
                "SELECT d.trade_date FROM ("
              + "   SELECT DISTINCT trade_date FROM broker_market_candles"
              + "   WHERE upper(coalesce(candle_mode,'')) = 'DAILY' AND trade_date >= ?1"
              + " ) d LEFT JOIN institutional_activity a"
              + "   ON a.trade_date = CAST(d.trade_date AS DATE) AND a.segment = 1"
              + " WHERE a.id IS NULL ORDER BY d.trade_date DESC")
                .setParameter(1, fromDate == null || fromDate.isBlank() ? "2026-01-01" : fromDate)
                .setMaxResults(120).getResultList();
            for (Object o : rows) if (o != null) missing.add(String.valueOf(o));
        } catch (Exception e) {
            log.warn("[FII/DII] Missing-session scan failed: {}", e.getMessage());
        }
        out.put("missing_sessions", missing);
        out.put("missing_count", missing.size());
        return out;
    }

    /** The code master, so the UI labels never hardcode what the database defines. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> codes() {
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            List<Object[]> rows = em.createNativeQuery(
                "SELECT code_type, code, label, COALESCE(description,'') FROM institutional_code"
              + " WHERE active = 1 ORDER BY code_type, sort_order, code").getResultList();
            for (Object[] r : rows) {
                String type = String.valueOf(r[0]);
                List<Map<String, Object>> list =
                    (List<Map<String, Object>>) out.computeIfAbsent(type, k -> new ArrayList<>());
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("code", r[1]);
                m.put("label", r[2]);
                m.put("description", r[3]);
                list.add(m);
            }
        } catch (Exception e) {
            log.warn("[FII/DII] Code master read failed: {}", e.getMessage());
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> find(String date, int category, int segment, int instrument) {
        List<Object[]> rows = em.createNativeQuery(
            "SELECT " + VIEW_COLS + " FROM v_institutional_activity"
          + " WHERE trade_date = CAST(?1 AS DATE) AND institution_category = ?2"
          + "   AND segment = ?3 AND instrument_category = ?4")
            .setParameter(1, date).setParameter(2, category)
            .setParameter(3, segment).setParameter(4, instrument)
            .getResultList();
        return rows.isEmpty() ? null : row(rows.get(0));
    }

    private static Map<String, Object> row(Object[] r) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < VIEW_KEYS.length && i < r.length; i++) {
            Object v = r[i];
            m.put(VIEW_KEYS[i], v instanceof java.sql.Date d ? d.toString()
                : v instanceof java.sql.Timestamp t ? t.toString() : v);
        }
        return m;
    }

    private static boolean sameNumber(Object a, Object b) {
        if (a == null || b == null) return a == b;
        try {
            return new BigDecimal(a.toString()).compareTo(new BigDecimal(b.toString())) == 0;
        } catch (NumberFormatException e) {
            return String.valueOf(a).equals(String.valueOf(b));
        }
    }

    private static BigDecimal dec(Object o) {
        if (o == null) return null;
        String s = String.valueOf(o).trim().replace(",", "");
        if (s.isEmpty()) return null;
        try { return new BigDecimal(s); } catch (NumberFormatException e) { return null; }
    }

    private static Long lng(Object o) {
        if (o instanceof Number n) return n.longValue();
        String s = o == null ? "" : String.valueOf(o).trim().replace(",", "");
        if (s.isEmpty()) return null;
        try { return Long.parseLong(s); } catch (NumberFormatException e) { return null; }
    }

    private static String str(Object o, String dflt) {
        if (o == null) return dflt;
        String s = String.valueOf(o).trim();
        return s.isEmpty() ? dflt : s;
    }

    private static int intOr(Object o, int dflt) {
        if (o instanceof Number n) return n.intValue();
        try { return Integer.parseInt(String.valueOf(o).trim()); }
        catch (Exception e) { return dflt; }
    }

    private static long num(Object o) { return o instanceof Number n ? n.longValue() : 0L; }
}
