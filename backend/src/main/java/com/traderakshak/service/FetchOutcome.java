package com.traderakshak.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The one honest status of a Broker fetch, decided from rows saved and dates failed - never from
 * the fetcher's own status text (Data Warehouse spec, R4 / BF-5).
 *
 * <p>Before this, DataController turned every status starting with "completed" into completed,
 * so "completed_with_issues" - a run that saved nothing - looked like a success.
 *
 * <ul>
 *   <li>{@code completed}: rows saved and no trading day failed; or nothing needed saving
 *       because every requested trading day was already stored ("Already up to date").</li>
 *   <li>{@code completed_partial}: rows saved, but at least one trading day failed.</li>
 *   <li>{@code no_data}: nothing saved because no file was published (or the range held no
 *       trading day).</li>
 *   <li>{@code failed}: nothing saved because of an error.</li>
 * </ul>
 */
public final class FetchOutcome {

    public static final String COMPLETED = "completed";
    public static final String PARTIAL = "completed_partial";
    public static final String NO_DATA = "no_data";
    public static final String FAILED = "failed";

    /** Day error codes that mean "the exchange had nothing for that day", not a fault. */
    private static final List<String> NOT_PUBLISHED = List.of("DW014", "DW007");
    /** Weekend and exchange holiday: never a failure (spec, shared rules). */
    private static final List<String> NOT_TRADING = List.of("DW001", "DW002", "DW012");
    /** Already fetched and complete (incremental fetch). */
    private static final String ALREADY_STORED = "DW009";

    private FetchOutcome() {}

    /**
     * @param result a result map from {@code DataFetchEngine.smartFetch}: its "status",
     *               "totalRows" (or "rowsImported"), "skippedDates" and "message".
     * @return status, reason, rowsSaved, datesFailed, datesNoData, datesAlreadyStored, datesNotTrading
     */
    public static Map<String, Object> classify(Map<String, Object> result) {
        int rows = number(result.containsKey("totalRows") ? result.get("totalRows") : result.get("rowsImported"));
        int failed = 0, noData = 0, already = 0, notTrading = 0;
        String firstFailure = null, firstNoData = null;
        Object skippedObj = result.get("skippedDates");
        if (skippedObj instanceof List<?> skipped) {
            for (Object o : skipped) {
                if (!(o instanceof Map<?, ?> d)) continue;
                String code = String.valueOf(d.get("errorCode") == null ? "" : d.get("errorCode"));
                String why = text(d.get("reason"), d.get("message"));
                if (ALREADY_STORED.equals(code)) already++;
                else if (NOT_TRADING.contains(code)) notTrading++;
                else if (NOT_PUBLISHED.contains(code)) { noData++; if (firstNoData == null) firstNoData = date(d) + why; }
                else { failed++; if (firstFailure == null) firstFailure = date(d) + why; }
            }
        }
        String engineStatus = String.valueOf(result.getOrDefault("status", ""));
        String engineMessage = text(result.get("message"), null);

        String status;
        String reason;
        if (FAILED.equals(engineStatus) && rows == 0) {
            status = FAILED;
            reason = engineMessage.isBlank() ? "The fetch failed before any date was tried." : engineMessage;
        } else if (rows > 0) {
            int bad = failed + noData;
            status = bad == 0 ? COMPLETED : PARTIAL;
            reason = bad == 0
                ? rows + " rows saved."
                : rows + " rows saved; " + bad + " trading day(s) not saved. First: " + (firstFailure != null ? firstFailure : firstNoData);
        } else if (failed > 0) {
            status = FAILED;
            reason = "Nothing saved. " + failed + " trading day(s) failed. First: " + firstFailure;
        } else if (noData > 0) {
            status = NO_DATA;
            reason = "Nothing saved: no file was published for " + noData + " trading day(s). First: " + firstNoData
                + " It may not be published yet; try again later or use Manual upload.";
        } else if (already > 0) {
            status = COMPLETED;
            reason = "Already up to date: all " + already + " trading day(s) are already stored.";
        } else {
            status = NO_DATA;
            reason = notTrading > 0
                ? "Nothing to fetch: the range holds no trading day (" + notTrading + " weekend or holiday date(s))."
                : "Nothing saved: no rows were found for the selected range.";
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", status);
        out.put("reason", reason);
        out.put("rowsSaved", rows);
        out.put("datesFailed", failed);
        out.put("datesNoData", noData);
        out.put("datesAlreadyStored", already);
        out.put("datesNotTrading", notTrading);
        return out;
    }

    /** Statuses that mean the activity has finished; anything else is still running. */
    public static boolean finished(String status) {
        return List.of(COMPLETED, PARTIAL, NO_DATA, FAILED, "stopped").contains(status);
    }

    private static int number(Object o) {
        if (o instanceof Number n) return n.intValue();
        try { return o == null ? 0 : Integer.parseInt(String.valueOf(o).trim()); } catch (NumberFormatException e) { return 0; }
    }

    private static String date(Map<?, ?> d) {
        Object day = d.get("date");
        return day == null ? "" : day + ": ";
    }

    private static String text(Object a, Object b) {
        if (a != null && !String.valueOf(a).isBlank()) return String.valueOf(a);
        return b == null ? "" : String.valueOf(b);
    }
}
