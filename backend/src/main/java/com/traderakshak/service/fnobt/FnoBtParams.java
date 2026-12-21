package com.traderakshak.service.fnobt;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Every setting the Backtesting study takes, with its default and its bounds, in one place.
 *
 * <p>The brief is explicit that the engine must not hold entry levels, exit levels, timeframes,
 * indicator settings or risk parameters, and that defaults must be offered but changeable. So the
 * engine reads values through {@link FnoBtConfig}, and the only place a number is written down is
 * this catalogue - which the screen also renders from, so a parameter added here appears on the
 * screen and is accepted by the validator without touching either.
 *
 * <p>The defaults are the brief's own: a 20-day average volume, Stochastic RSI (14, 28, 3, 3), and
 * the comparison directions of its section 3 table.
 */
public final class FnoBtParams {

    private FnoBtParams() {}

    /** What the screen renders and what a saved value is checked against. */
    public record Param(String key, String label, String group, String type,
                        String defaultValue, Double min, Double max, String help) {}

    public static final String TF = "timeframe";

    private static final List<Param> ALL = List.of(
        // ── screening (brief section 3) ───────────────────────────────────────────────────────
        new Param("screen.avgVolumePeriod", "Average volume period", "SCREEN", "INT", "20", 2.0, 250.0,
            "Completed sessions averaged. The live scan uses 20."),
        new Param("screen.volVsAvgOp", "Volume vs average", "SCREEN", "OP", "GT", null, null,
            "Condition 1."),
        new Param("screen.volVsAvgEnabled", "Condition 1 on", "SCREEN", "BOOLEAN", "true", null, null, null),
        new Param("screen.volVsPrevOp", "Volume vs previous session", "SCREEN", "OP", "GT", null, null,
            "Condition 2."),
        new Param("screen.volVsPrevEnabled", "Condition 2 on", "SCREEN", "BOOLEAN", "true", null, null, null),
        new Param("screen.priceVsRefOp", "Price vs reference", "SCREEN", "OP", "LT", null, null,
            "Condition 3."),
        new Param("screen.priceVsRefEnabled", "Condition 3 on", "SCREEN", "BOOLEAN", "true", null, null, null),
        new Param("screen.priceReference", "Price reference", "SCREEN", "REF", "PREV_CLOSE", null, null,
            "What the price is compared against."),
        new Param("screen.anyOf", "Combine screening with", "SCREEN", "BOOLEAN", "false", null, null,
            "Off means every enabled condition must hold, which is the brief's default."),

        // ── indicator (brief section 4) ───────────────────────────────────────────────────────
        new Param("ind.rsiPeriod", "RSI period", "INDICATOR", "INT", "14", 2.0, 100.0, null),
        new Param("ind.stochPeriod", "Stochastic period", "INDICATOR", "INT", "28", 2.0, 200.0, null),
        new Param("ind.smoothK", "%K smoothing", "INDICATOR", "INT", "3", 1.0, 50.0, null),
        new Param("ind.smoothD", "%D smoothing", "INDICATOR", "INT", "3", 1.0, 50.0, null),

        // ── timeframe (brief section 7) ───────────────────────────────────────────────────────
        new Param(TF, "Timeframe", "TIMEFRAME", "TF", "DAILY", null, null,
            "Only timeframes with stored history can be chosen."),

        // ── capital and sizing (brief section 9H) ─────────────────────────────────────────────
        new Param("cap.initialCapital", "Initial capital", "CAPITAL", "DOUBLE", "1000000", 1000.0, 1.0e11, null),
        new Param("cap.sizingMethod", "Position sizing", "CAPITAL", "SIZING", "PCT_OF_CAPITAL", null, null,
            "Percentage of capital, or a fixed quantity."),
        new Param("cap.perTradePct", "Capital per position (%)", "CAPITAL", "DOUBLE", "10", 0.01, 100.0, null),
        new Param("cap.fixedQty", "Fixed quantity", "CAPITAL", "INT", "0", 0.0, 1.0e7,
            "Used when sizing is a fixed quantity."),
        new Param("cap.maxOpenPositions", "Maximum open positions", "CAPITAL", "INT", "5", 1.0, 500.0, null),
        new Param("cap.maxDailyTrades", "Maximum positions a day", "CAPITAL", "INT", "5", 1.0, 500.0, null),
        new Param("cap.allowMultiplePerSymbol", "Allow more than one per stock", "CAPITAL", "BOOLEAN", "false",
            null, null, "Off by default, as the brief asks."),

        // ── risk and closing (brief section 6C) ───────────────────────────────────────────────
        new Param("risk.protectivePct", "Protective level (%)", "RISK", "DOUBLE", "2", 0.0, 100.0,
            "Adverse move at which the position is closed. 0 switches it off."),
        new Param("risk.objectivePct", "Objective level (%)", "RISK", "DOUBLE", "4", 0.0, 100.0,
            "Favourable move at which the position is closed. 0 switches it off."),
        new Param("risk.maxHoldBars", "Maximum bars held", "RISK", "INT", "0", 0.0, 10000.0, "0 switches it off."),
        new Param("risk.maxHoldDays", "Maximum days held", "RISK", "INT", "10", 0.0, 3650.0, "0 switches it off."),
        new Param("risk.sessionCloseOut", "Close out at session close", "RISK", "BOOLEAN", "false", null, null,
            "Meaningful on an intraday timeframe only."),
        new Param("risk.closePriority", "Closing priority", "RISK", "LIST",
            "PROTECTIVE,OBJECTIVE,INDICATOR,MAX_HOLD,SESSION_CLOSE", null, null,
            "Order the closing reasons are tested in."),
        new Param("risk.slippageBps", "Slippage (basis points)", "RISK", "DOUBLE", "5", 0.0, 1000.0,
            "Applied against the position on both legs."),

        // ── execution ────────────────────────────────────────────────────────────────────────
        new Param("exec.openOn", "Open on", "EXECUTION", "OPENON", "NEXT_BAR_OPEN", null, null,
            "The bar after the one that satisfied the rule. The same bar's close was not knowable "
          + "when the rule fired, so it is not offered.")
    );

    private static final Map<String, Param> BY_KEY = new LinkedHashMap<>();
    static { for (Param p : ALL) BY_KEY.put(p.key(), p); }

    public static List<Param> all() { return ALL; }

    public static Param get(String key) { return BY_KEY.get(key); }

    /** The catalogue's defaults, for a configuration nobody has edited yet. */
    public static Map<String, String> defaults() {
        Map<String, String> m = new LinkedHashMap<>();
        for (Param p : ALL) m.put(p.key(), p.defaultValue());
        return m;
    }

    /** Comparison operators a screening condition may use. */
    public static List<String> operators() { return List.of("GT", "GTE", "LT", "LTE", "EQ", "NEQ"); }

    /** What a screening price may be compared against. */
    public static List<String> priceReferences() {
        return List.of("PREV_CLOSE", "PREV_OPEN", "PREV_HIGH", "PREV_LOW", "SESSION_OPEN");
    }

    /** Operand names an opening or closing rule may read. */
    public static List<String> ruleOperands() { return List.of("K", "D", "LEVEL"); }

    /** How an opening or closing rule may relate its two sides. */
    public static List<String> ruleOperators() {
        return List.of("CROSSES_ABOVE", "CROSSES_BELOW", "GREATER_THAN", "LESS_THAN");
    }
}
