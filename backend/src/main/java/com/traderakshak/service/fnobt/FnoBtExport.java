package com.traderakshak.service.fnobt;

import java.util.List;
import java.util.Map;

/**
 * The trade list as CSV, which Excel opens directly.
 *
 * <p>The universe note travels with the export. A spreadsheet outlives the screen it came from, and
 * a column of net figures with no record that the universe was backdated is exactly the artefact
 * someone quotes a year later.
 */
public final class FnoBtExport {

    private FnoBtExport() {}

    private static final String[] HEADERS = {
        "Symbol", "Qualifying date", "Open date", "Open time", "Open price", "Open %K", "Open %D",
        "Close date", "Close time", "Close price", "Close %K", "Close %D", "Closed by",
        "Bars held", "Days held", "Quantity", "Gross P/L", "Charges", "Net P/L", "Outcome"
    };

    private static final String[] KEYS = {
        "symbol", "qualifyingDate", "openDate", "openTime", "openPrice", "openK", "openD",
        "closeDate", "closeTime", "closePrice", "closeK", "closeD", "closeRule",
        "holdingBars", "holdingDays", "quantity", "grossPnl", "charges", "netPnl", "outcome"
    };

    public static String csv(List<Map<String, Object>> rows, String universeNote) {
        StringBuilder sb = new StringBuilder();
        sb.append("# This is not a buy or sell call. It is only for education purpose.\n");
        if (universeNote != null && !universeNote.isBlank()) sb.append("# ").append(universeNote).append('\n');
        sb.append(String.join(",", HEADERS)).append('\n');
        if (rows != null) {
            for (Map<String, Object> r : rows) {
                for (int i = 0; i < KEYS.length; i++) {
                    if (i > 0) sb.append(',');
                    sb.append(cell(r.get(KEYS[i])));
                }
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    /**
     * One cell, quoted where it has to be. A leading =, +, - or @ is prefixed with a quote so a
     * spreadsheet treats it as text: a symbol or a rule name must never be run as a formula.
     */
    static String cell(Object v) {
        if (v == null) return "";
        String s = String.valueOf(v);
        if (!s.isEmpty() && "=+-@".indexOf(s.charAt(0)) >= 0 && !isNumber(s)) s = "'" + s;
        if (s.indexOf(',') >= 0 || s.indexOf('"') >= 0 || s.indexOf('\n') >= 0)
            return '"' + s.replace("\"", "\"\"") + '"';
        return s;
    }

    static boolean isNumber(String s) {
        try { Double.parseDouble(s); return true; } catch (NumberFormatException e) { return false; }
    }
}
