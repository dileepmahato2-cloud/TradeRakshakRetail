package com.traderakshak.service.chart;

import java.util.*;

/**
 * Ready-made indicators for the builder. Each is an ordinary definition (ChartBuilderTest checks every
 * one); a user opens a template, changes it and saves it as their own.
 */
public final class ChartBuilderTemplates {

    private ChartBuilderTemplates() {}

    private static Map<String, Object> src(String s) { return Map.of("src", s); }
    private static Map<String, Object> num(double v) { return Map.of("num", v); }
    private static Map<String, Object> step(String id) { return Map.of("step", id); }

    private static Map<String, Object> s(String id, String name, String op, boolean plot, String color, Object... args) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id); m.put("name", name); m.put("op", op); m.put("args", List.of(args)); m.put("plot", plot); m.put("color", color);
        return m;
    }

    private static Map<String, Object> out(Map<String, Object> step, String out) { step.put("out", out); return step; }

    private static Map<String, Object> t(String key, String name, String about, String display, List<Double> levels, Object... steps) {
        Map<String, Object> def = new LinkedHashMap<>();
        def.put("version", ChartBuilder.VERSION); def.put("display", display); def.put("levels", levels); def.put("steps", List.of(steps));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key); m.put("name", name); m.put("about", about); m.put("definition", def);
        return m;
    }

    static final String BLUE = "#2563eb", AMBER = "#f59e0b", VIOLET = "#8b5cf6", TEAL = "#14b8a6", GREY = "#64748b";

    public static List<Map<String, Object>> all() {
        return List.of(
            t("ema_cross", "Two EMAs and their cross", "EMA 9 and EMA 21 over the candles, and a condition for EMA 9 crossing above EMA 21.", "overlay", List.of(),
                s("s1", "EMA 9", "ema", true, AMBER, src("close"), num(9)),
                s("s2", "EMA 21", "ema", true, VIOLET, src("close"), num(21)),
                s("s3", "EMA 9 crosses above", "cross_above", false, BLUE, step("s1"), step("s2"))),
            t("rsi_levels", "RSI with 30 and 70", "RSI 14 of the close in its own pane, with lines at 30 and 70.", "pane", List.of(30.0, 70.0),
                s("s1", "RSI 14", "rsi", true, VIOLET, src("close"), num(14))),
            t("rsi_smooth", "Smoothed RSI", "RSI 14 and its 9-candle SMA.", "pane", List.of(50.0),
                s("s1", "RSI 14", "rsi", true, VIOLET, src("close"), num(14)),
                s("s2", "RSI average", "sma", true, AMBER, step("s1"), num(9))),
            t("bb_width", "Bollinger Band width %", "Upper minus lower band as a per cent of the middle band.", "pane", List.of(),
                out(s("s1", "Upper", "bb", false, GREY, src("close"), num(20), num(2)), "upper"),
                out(s("s2", "Lower", "bb", false, GREY, src("close"), num(20), num(2)), "lower"),
                out(s("s3", "Middle", "bb", false, GREY, src("close"), num(20), num(2)), "middle"),
                s("s4", "Gap", "sub", false, GREY, step("s1"), step("s2")),
                s("s5", "Gap over middle", "div", false, GREY, step("s4"), step("s3")),
                s("s6", "Width %", "mul", true, TEAL, step("s5"), num(100))),
            t("dist_sma", "Distance from the 50 SMA %", "How far the close is from its 50-candle average, in per cent.", "pane", List.of(0.0),
                s("s1", "SMA 50", "sma", false, GREY, src("close"), num(50)),
                s("s2", "Close minus SMA", "sub", false, GREY, src("close"), step("s1")),
                s("s3", "Ratio", "div", false, GREY, step("s2"), step("s1")),
                s("s4", "Distance %", "mul", true, BLUE, step("s3"), num(100))),
            t("vol_ratio", "Volume against its average", "Volume divided by the 20-candle average volume. 1 = an ordinary day.", "pane", List.of(1.0),
                s("s1", "Average volume", "avgvol", false, GREY, num(20)),
                s("s2", "Volume ratio", "div", true, TEAL, src("volume"), step("s1"))),
            t("channel", "20-candle high and low", "The highest high, the lowest low and their middle over 20 candles.", "overlay", List.of(),
                s("s1", "20 high", "highest", true, TEAL, src("high"), num(20)),
                s("s2", "20 low", "lowest", true, VIOLET, src("low"), num(20)),
                s("s3", "Sum", "add", false, GREY, step("s1"), step("s2")),
                s("s4", "Middle", "div", true, GREY, step("s3"), num(2))),
            t("atr_pct", "ATR as % of price", "ATR 14 divided by the close, in per cent.", "pane", List.of(),
                s("s1", "ATR 14", "atr", false, GREY, num(14)),
                s("s2", "ATR over close", "div", false, GREY, step("s1"), src("close")),
                s("s3", "ATR %", "mul", true, AMBER, step("s2"), num(100))),
            t("macd_lines", "MACD lines", "MACD 12, 26, 9: the MACD line and its average, with a zero line.", "pane", List.of(0.0),
                out(s("s1", "MACD", "macd", true, BLUE, src("close"), num(12), num(26), num(9)), "macd"),
                out(s("s2", "Average", "macd", true, AMBER, src("close"), num(12), num(26), num(9)), "average")),
            t("roc", "Rate of change 10", "Per cent change of the close over 10 candles, with a zero line.", "pane", List.of(0.0),
                s("s1", "ROC 10", "roc", true, BLUE, src("close"), num(10)))
        );
    }

    /**
     * Starting conditions for marker rules (phase 4). Each ends in one condition step; the person picks
     * the numbers. Neutral names: they say what the data did, never what to do.
     */
    public static List<Map<String, Object>> conditions() {
        return List.of(
            t("c_rsi_below", "RSI 14 below 30", "Candles where RSI 14 of the close is below 30.", "pane", List.of(30.0),
                s("s1", "RSI 14", "rsi", true, VIOLET, src("close"), num(14)),
                s("s2", "RSI below 30", "lt", false, BLUE, step("s1"), num(30))),
            t("c_rsi_above", "RSI 14 above 70", "Candles where RSI 14 of the close is above 70.", "pane", List.of(70.0),
                s("s1", "RSI 14", "rsi", true, VIOLET, src("close"), num(14)),
                s("s2", "RSI above 70", "gt", false, BLUE, step("s1"), num(70))),
            t("c_rsi_cross50", "RSI 14 crosses above 50", "The candle where RSI 14 moves from 50 or less to above 50.", "pane", List.of(50.0),
                s("s1", "RSI 14", "rsi", true, VIOLET, src("close"), num(14)),
                s("s2", "RSI crosses 50", "cross_above", false, BLUE, step("s1"), num(50))),
            t("c_close_sma", "Close crosses above SMA 50", "The candle where the close moves from at or below its 50-candle average to above it.", "overlay", List.of(),
                s("s1", "SMA 50", "sma", true, AMBER, src("close"), num(50)),
                s("s2", "Close crosses SMA 50", "cross_above", false, BLUE, src("close"), step("s1"))),
            t("c_ema_cross", "EMA 9 crosses above EMA 21", "The candle where EMA 9 moves above EMA 21.", "overlay", List.of(),
                s("s1", "EMA 9", "ema", true, AMBER, src("close"), num(9)),
                s("s2", "EMA 21", "ema", true, VIOLET, src("close"), num(21)),
                s("s3", "EMA 9 crosses EMA 21", "cross_above", false, BLUE, step("s1"), step("s2"))),
            t("c_volume", "Volume over 2x its average", "Candles whose volume is more than twice the 20-candle average.", "pane", List.of(),
                s("s1", "Average volume", "avgvol", true, TEAL, num(20)),
                s("s2", "Twice the average", "mul", false, GREY, step("s1"), num(2)),
                s("s3", "Volume over 2x", "gt", false, BLUE, src("volume"), step("s2"))),
            t("c_bb_upper", "Close above the upper band", "Candles closing above the upper Bollinger Band (20, 2).", "overlay", List.of(),
                out(s("s1", "Upper band", "bb", true, GREY, src("close"), num(20), num(2)), "upper"),
                s("s2", "Close above upper", "gt", false, BLUE, src("close"), step("s1"))),
            t("c_macd", "MACD crosses above its average", "The candle where the MACD line (12, 26, 9) moves above its average line.", "pane", List.of(0.0),
                out(s("s1", "MACD", "macd", true, BLUE, src("close"), num(12), num(26), num(9)), "macd"),
                out(s("s2", "Average", "macd", true, AMBER, src("close"), num(12), num(26), num(9)), "average"),
                s("s3", "MACD crosses average", "cross_above", false, BLUE, step("s1"), step("s2")))
        );
    }
}
