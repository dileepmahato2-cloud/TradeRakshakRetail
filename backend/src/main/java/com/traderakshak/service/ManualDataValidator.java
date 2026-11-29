package com.traderakshak.service;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Validation for manually entered or corrected market and financial data.
 *
 * <p>Pure and static on purpose. These are the rules that decide whether a hand-typed price is
 * allowed anywhere near the candle table that 25 other classes read, so they must be testable
 * without a database, a broker or a Spring context - and they must be the same rules whether a
 * row arrives from the single-entry form or from row 4,812 of a spreadsheet.
 *
 * <p>Two principles run through all of it:
 *
 * <ul>
 *   <li><b>Never silently modify.</b> A row that fails is returned with its reasons, not
 *       quietly coerced into something that passes. The specification says this directly, and
 *       a silently "fixed" OHLC bar is worse than a rejected one because nobody knows to
 *       look at it.</li>
 *   <li><b>Cannot be checked is not the same as wrong.</b> A missing optional field, or a
 *       trading-day check with no calendar loaded, produces a WARNING rather than an error.
 *       Rejecting data for the absence of a check is how a correction becomes impossible on
 *       exactly the day it is needed.</li>
 * </ul>
 */
public final class ManualDataValidator {

    private ManualDataValidator() { }

    /** Severity of a single finding. Only ERROR blocks a row. */
    public enum Severity { ERROR, WARNING }

    /** One validation finding, carrying the field and the row it belongs to. */
    public record Finding(String field, Severity severity, String message) {
        @Override public String toString() {
            return severity + " [" + field + "] " + message;
        }
    }

    /** The outcome for one row. */
    public record Result(boolean valid, List<Finding> findings) {
        public List<Finding> errors() {
            return findings.stream().filter(f -> f.severity() == Severity.ERROR).toList();
        }
        public List<Finding> warnings() {
            return findings.stream().filter(f -> f.severity() == Severity.WARNING).toList();
        }
        /** One line per finding, for the validation_errors column and the row-level report. */
        public String summary() {
            return findings.isEmpty() ? "" : String.join("; ",
                findings.stream().map(Finding::toString).toList());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Technical (OHLCV) rows
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Validate one manual technical row.
     *
     * @param tradingDays the exchange calendar's trading days, for the date check. Pass null or
     *        empty when no calendar is loaded: the check then WARNS instead of failing, because
     *        a correction must not be blocked by the absence of a holiday list.
     */
    public static Result validateTechnical(Map<String, Object> row, List<String> tradingDays) {
        List<Finding> out = new ArrayList<>();

        // ── mandatory identity ──────────────────────────────────────────────
        requireText(out, row, "symbol", "Symbol is required.");
        requireText(out, row, "exchange", "Exchange is required.");
        requireText(out, row, "trade_date", "Trading date is required.");
        requireText(out, row, "timeframe", "Timeframe is required.");

        // ── date shape and calendar ─────────────────────────────────────────
        String dateText = text(row.get("trade_date"));
        LocalDate date = null;
        if (!dateText.isEmpty()) {
            try {
                date = LocalDate.parse(dateText);
            } catch (DateTimeParseException e) {
                out.add(new Finding("trade_date", Severity.ERROR,
                    "Trading date must be yyyy-MM-dd; got \"" + dateText + "\"."));
            }
        }
        if (date != null) {
            if (date.isAfter(LocalDate.now())) {
                out.add(new Finding("trade_date", Severity.ERROR,
                    "Trading date " + date + " is in the future."));
            } else if (tradingDays == null || tradingDays.isEmpty()) {
                out.add(new Finding("trade_date", Severity.WARNING,
                    "No exchange calendar was available, so the trading-day check did not run."));
            } else if (!tradingDays.contains(date.toString())) {
                // An error, not a warning: a bar on a day the exchange did not trade is not a
                // correction, it is a new and wrong fact.
                out.add(new Finding("trade_date", Severity.ERROR,
                    date + " is not a trading day on this exchange's calendar."));
            }
        }

        // ── prices ──────────────────────────────────────────────────────────
        Double open = number(out, row, "open", true);
        Double high = number(out, row, "high", true);
        Double low = number(out, row, "low", true);
        Double close = number(out, row, "close", true);
        number(out, row, "previous_close", false);

        for (String f : new String[]{"open", "high", "low", "close", "previous_close"}) {
            Double v = asDouble(row.get(f));
            // Zero is rejected along with negatives: a traded price of zero is not a price,
            // and it propagates as a division by zero through every return calculation.
            if (v != null && v <= 0) {
                out.add(new Finding(f, Severity.ERROR,
                    capitalise(f) + " must be greater than zero; got " + trim(v) + "."));
            }
        }

        if (high != null && low != null && high < low) {
            out.add(new Finding("high", Severity.ERROR,
                "High " + trim(high) + " is below Low " + trim(low) + "."));
        }
        if (high != null && low != null && high >= low) {
            if (open != null && (open > high || open < low)) {
                out.add(new Finding("open", Severity.ERROR,
                    "Open " + trim(open) + " is outside the High-Low range "
                  + trim(low) + "-" + trim(high) + "."));
            }
            if (close != null && (close > high || close < low)) {
                out.add(new Finding("close", Severity.ERROR,
                    "Close " + trim(close) + " is outside the High-Low range "
                  + trim(low) + "-" + trim(high) + "."));
            }
        }

        // ── volume and derived quantities ───────────────────────────────────
        Double volume = asDouble(row.get("volume"));
        if (row.containsKey("volume") && volume == null && !text(row.get("volume")).isEmpty()) {
            out.add(new Finding("volume", Severity.ERROR,
                "Volume must be a number; got \"" + text(row.get("volume")) + "\"."));
        }
        if (volume != null && volume < 0) {
            // Negative volume is always invalid. Zero is NOT: a listed instrument can trade
            // nothing on a session, and rejecting that would make an honest zero unenterable.
            out.add(new Finding("volume", Severity.ERROR,
                "Volume cannot be negative; got " + trim(volume) + "."));
        }
        Double turnover = asDouble(row.get("turnover"));
        if (turnover != null && turnover < 0) {
            out.add(new Finding("turnover", Severity.ERROR,
                "Turnover cannot be negative; got " + trim(turnover) + "."));
        }
        Double vwap = asDouble(row.get("vwap"));
        if (vwap != null && high != null && low != null && high >= low
                && (vwap > high || vwap < low)) {
            out.add(new Finding("vwap", Severity.ERROR,
                "VWAP " + trim(vwap) + " is outside the High-Low range "
              + trim(low) + "-" + trim(high) + " - a volume-weighted average price cannot be."));
        }

        Double delivQty = asDouble(row.get("delivery_quantity"));
        if (delivQty != null && delivQty < 0) {
            out.add(new Finding("delivery_quantity", Severity.ERROR,
                "Delivery quantity cannot be negative."));
        }
        if (delivQty != null && volume != null && volume > 0 && delivQty > volume) {
            out.add(new Finding("delivery_quantity", Severity.ERROR,
                "Delivery quantity " + trim(delivQty) + " exceeds the session's volume "
              + trim(volume) + "."));
        }
        Double delivPct = asDouble(row.get("delivery_percentage"));
        if (delivPct != null && (delivPct < 0 || delivPct > 100)) {
            out.add(new Finding("delivery_percentage", Severity.ERROR,
                "Delivery percentage must be between 0 and 100; got " + trim(delivPct) + "."));
        }

        if (text(row.get("source")).isEmpty()) {
            // A warning, not an error: the entry is still usable, but an unsourced manual price
            // is exactly what the evidence requirement exists to discourage.
            out.add(new Finding("source", Severity.WARNING,
                "No source was given. Manual data without a source cannot be verified later."));
        }

        return finish(out);
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Fundamental rows
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Validate one manual fundamental row.
     *
     * <p>The publication date carries most of the weight here. Without it, or with it set
     * before the period it reports on, point-in-time screening cannot work and a backtest will
     * use a result that was not public when the trade was taken.
     */
    public static Result validateFundamental(Map<String, Object> row) {
        List<Finding> out = new ArrayList<>();

        requireText(out, row, "symbol", "Symbol is required.");
        requireText(out, row, "financial_year", "Financial year is required.");
        requireText(out, row, "period_label", "Reporting period is required.");
        requireText(out, row, "publication_date",
            "Publication date is required - without it this figure cannot be used in "
          + "point-in-time screening without creating look-ahead bias.");

        String basis = text(row.get("statement_basis")).toUpperCase(Locale.ROOT);
        if (basis.isEmpty()) {
            out.add(new Finding("statement_basis", Severity.ERROR,
                "Consolidated or Standalone must be stated - the two are different statements "
              + "about the same company and must never be compared with each other."));
        } else if (!basis.equals("CONSOLIDATED") && !basis.equals("STANDALONE")) {
            out.add(new Finding("statement_basis", Severity.ERROR,
                "Statement basis must be CONSOLIDATED or STANDALONE; got \"" + basis + "\"."));
        }

        LocalDate published = null;
        String pubText = text(row.get("publication_date"));
        if (!pubText.isEmpty()) {
            try {
                published = LocalDate.parse(pubText);
                if (published.isAfter(LocalDate.now())) {
                    out.add(new Finding("publication_date", Severity.ERROR,
                        "Publication date " + published + " is in the future."));
                }
            } catch (DateTimeParseException e) {
                out.add(new Finding("publication_date", Severity.ERROR,
                    "Publication date must be yyyy-MM-dd; got \"" + pubText + "\"."));
            }
        }

        String periodEndText = text(row.get("period_end_date"));
        if (published != null && !periodEndText.isEmpty()) {
            try {
                LocalDate periodEnd = LocalDate.parse(periodEndText);
                if (published.isBefore(periodEnd)) {
                    out.add(new Finding("publication_date", Severity.ERROR,
                        "Publication date " + published + " is before the period it reports on, "
                      + "which ended " + periodEnd + "."));
                }
            } catch (DateTimeParseException e) {
                out.add(new Finding("period_end_date", Severity.ERROR,
                    "Period end date must be yyyy-MM-dd; got \"" + periodEndText + "\"."));
            }
        }

        // Figures that cannot be negative for any company.
        for (String f : new String[]{"revenue", "total_income", "total_assets",
                                     "total_liabilities", "borrowings", "current_assets"}) {
            Double v = asDouble(row.get(f));
            if (v != null && v < 0) {
                out.add(new Finding(f, Severity.ERROR,
                    capitalise(f) + " cannot be negative; got " + trim(v) + "."));
            }
        }
        // Figures that legitimately CAN be negative - a loss-making company has negative PAT,
        // and operating cash flow is often negative while a business is growing. Flagging
        // those as invalid would make real companies unenterable.

        // Shareholding must be a percentage, and the parts cannot exceed the whole.
        double holdingTotal = 0;
        boolean anyHolding = false;
        for (String f : new String[]{"promoter_holding", "fii_holding", "dii_holding",
                                     "mutual_fund_holding", "insurance_holding",
                                     "public_holding", "retail_holding", "promoter_pledge"}) {
            Double v = asDouble(row.get(f));
            if (v == null) continue;
            if (v < 0 || v > 100) {
                out.add(new Finding(f, Severity.ERROR,
                    capitalise(f) + " must be a percentage between 0 and 100; got "
                  + trim(v) + "."));
                continue;
            }
            // Pledge is a share OF the promoter holding, not of the company, so it is checked
            // separately and never added to the total.
            if (!f.equals("promoter_pledge")) {
                holdingTotal += v;
                anyHolding = true;
            }
        }
        if (anyHolding && holdingTotal > 100.5) {
            // Half a point of tolerance: filings round each line to two decimals, so an honest
            // breakdown can legitimately sum a little over 100.
            out.add(new Finding("shareholding", Severity.ERROR,
                "The shareholding breakdown sums to " + trim(holdingTotal)
              + "%, which is more than the company."));
        }
        Double pledge = asDouble(row.get("promoter_pledge"));
        Double promoter = asDouble(row.get("promoter_holding"));
        if (pledge != null && promoter != null && pledge > promoter + 0.01) {
            out.add(new Finding("promoter_pledge", Severity.ERROR,
                "Promoter pledge " + trim(pledge) + "% exceeds the promoter holding "
              + trim(promoter) + "% it is a share of."));
        }

        if (text(row.get("source_name")).isEmpty()) {
            out.add(new Finding("source_name", Severity.WARNING,
                "No source document was given. A financial figure without a source cannot be "
              + "checked against the filing it came from."));
        }

        return finish(out);
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Maker-checker
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * May this user approve this entry?
     *
     * <p>Static and parameterised rather than reading the security context, so the rule is
     * testable and so the decision cannot differ between the screen that hides the button and
     * the endpoint that performs the approval. Hiding a button is not a control.
     *
     * @param requiresMakerChecker whether a second pair of eyes is demanded for this entry
     * @param createdBy            who proposed it
     * @param submittedBy          who submitted it, where that differs from the proposer
     * @param approverId           who is attempting the approval
     * @return null when the approval is allowed, otherwise the reason it is refused
     */
    public static String makerCheckerRefusal(boolean requiresMakerChecker,
                                             Long createdBy, Long submittedBy, Long approverId) {
        if (approverId == null) {
            return "The approver could not be identified, so this approval cannot be recorded.";
        }
        if (!requiresMakerChecker) return null;
        if (approverId.equals(createdBy)) {
            return "Maker-checker: the person who proposed this change cannot approve it. "
                 + "Ask a second authorised user to review it.";
        }
        // Also refused for whoever submitted it, not only whoever typed it. One user drafting
        // and another submitting-and-approving would otherwise satisfy the letter of the rule
        // while defeating its purpose.
        if (submittedBy != null && approverId.equals(submittedBy)) {
            return "Maker-checker: the person who submitted this change cannot approve it. "
                 + "Ask a second authorised user to review it.";
        }
        return null;
    }

    /**
     * Is this a legal workflow move?
     *
     * @return null when allowed, otherwise why not.
     */
    public static String transitionRefusal(String from, String to) {
        String f = from == null ? "" : from.trim().toUpperCase(Locale.ROOT);
        String t = to == null ? "" : to.trim().toUpperCase(Locale.ROOT);
        if (f.equals(t)) return null;   // a no-op move is harmless

        Map<String, List<String>> allowed = new LinkedHashMap<>();
        allowed.put("DRAFT", List.of("SUBMITTED", "REJECTED"));
        allowed.put("SUBMITTED", List.of("PENDING_REVIEW", "APPROVED", "REJECTED", "DRAFT"));
        allowed.put("PENDING_REVIEW", List.of("APPROVED", "REJECTED", "DRAFT"));
        // Approved goes to IMPORTED when applied. REJECTED stays reachable so an approval
        // spotted as wrong before it is applied can still be stopped.
        allowed.put("APPROVED", List.of("IMPORTED", "REJECTED"));
        // A rejection is the end of that proposal. Re-opening it would let an entry be
        // rejected and then quietly approved with no new submission in the audit trail.
        allowed.put("REJECTED", List.of());
        allowed.put("IMPORTED", List.of("REVERSED"));
        // Reversed is terminal. Re-importing would overwrite the record a second time with no
        // fresh approval.
        allowed.put("REVERSED", List.of());

        if (!allowed.containsKey(f)) {
            return "\"" + from + "\" is not a known status.";
        }
        if (!allowed.get(f).contains(t)) {
            return "A manual entry cannot move from " + f + " to " + t
                 + (allowed.get(f).isEmpty()
                        ? " - " + f + " is final."
                        : ". From " + f + " it can only go to " + String.join(" or ", allowed.get(f)) + ".");
        }
        return null;
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Plumbing
    // ═══════════════════════════════════════════════════════════════════════════

    private static Result finish(List<Finding> findings) {
        boolean valid = findings.stream().noneMatch(f -> f.severity() == Severity.ERROR);
        return new Result(valid, List.copyOf(findings));
    }

    private static void requireText(List<Finding> out, Map<String, Object> row,
                                    String field, String message) {
        if (text(row.get(field)).isEmpty()) {
            out.add(new Finding(field, Severity.ERROR, message));
        }
    }

    private static Double number(List<Finding> out, Map<String, Object> row,
                                 String field, boolean mandatory) {
        Object raw = row.get(field);
        String asText = text(raw);
        if (asText.isEmpty()) {
            if (mandatory) {
                out.add(new Finding(field, Severity.ERROR, capitalise(field) + " is required."));
            }
            return null;
        }
        Double v = asDouble(raw);
        if (v == null) {
            out.add(new Finding(field, Severity.ERROR,
                capitalise(field) + " must be a number; got \"" + asText + "\"."));
        }
        return v;
    }

    static Double asDouble(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return n.doubleValue();
        String s = String.valueOf(o).trim().replace(",", "");
        if (s.isEmpty()) return null;
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String text(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static String capitalise(String field) {
        String s = field.replace('_', ' ');
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    /** Whole numbers without a trailing .0, so a message reads "5" rather than "5.0". */
    private static String trim(double v) {
        return v == Math.floor(v) && !Double.isInfinite(v)
            ? String.valueOf((long) v) : String.valueOf(v);
    }
}
