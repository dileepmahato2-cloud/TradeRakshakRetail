package com.traderakshak.service.fnobt;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One configuration as the engine reads it: the catalogue's defaults with the reader's saved values
 * laid over them, plus the opening, closing and extra screening rules.
 *
 * <p>Reading through this rather than from a field per setting is what keeps the engine free of
 * hardcoded levels. A setting the reader never touched resolves to the catalogue default, so a
 * configuration saved before a parameter existed still runs.
 */
public final class FnoBtConfig {

    /** One opening, closing or screening rule. */
    public record Rule(String side, String left, String operator, String right,
                       Double level, Double guard, int group, boolean anyOf, boolean enabled, String label) {

        /** The name shown on screen and stored on a trade, built once so screen and export agree. */
        public String describe() {
            if (label != null && !label.isBlank()) return label;
            String op = switch (operator) {
                case "CROSSES_ABOVE" -> "crosses above";
                case "CROSSES_BELOW" -> "crosses below";
                case "GREATER_THAN"  -> "above";
                case "LESS_THAN"     -> "below";
                default              -> operator.toLowerCase().replace('_', ' ');
            };
            String rhs = "LEVEL".equals(right) || right == null
                ? (level == null ? "?" : trim(level))
                : "%" + right;
            String s = "%" + left + " " + op + " " + rhs;
            if (guard != null) s += ", both above " + trim(guard);
            return s;
        }

        private static String trim(double d) {
            return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
        }
    }

    private final Map<String, String> values = new LinkedHashMap<>(FnoBtParams.defaults());
    private final List<Rule> rules = new ArrayList<>();
    private List<String> symbols = List.of();
    private LocalDate from;
    private LocalDate to;

    public static FnoBtConfig withDefaults() { return new FnoBtConfig(); }

    public FnoBtConfig put(String key, String value) {
        if (key != null && value != null) values.put(key, value);
        return this;
    }

    public FnoBtConfig putAll(Map<String, String> m) {
        if (m != null) m.forEach(this::put);
        return this;
    }

    public FnoBtConfig addRule(Rule r) { if (r != null) rules.add(r); return this; }

    public FnoBtConfig range(LocalDate from, LocalDate to) { this.from = from; this.to = to; return this; }

    public FnoBtConfig symbols(List<String> s) { this.symbols = s == null ? List.of() : List.copyOf(s); return this; }

    public LocalDate from() { return from; }
    public LocalDate to()   { return to; }
    public List<String> symbols() { return symbols; }
    public Map<String, String> values() { return Map.copyOf(values); }

    public List<Rule> rules(String side) {
        return rules.stream().filter(r -> r.side().equals(side) && r.enabled()).toList();
    }

    public List<Rule> allRules() { return List.copyOf(rules); }

    // ───────────────────────────────────────────────────────────────── typed reads

    public String str(String key) {
        String v = values.get(key);
        if (v != null && !v.isBlank()) return v;
        FnoBtParams.Param p = FnoBtParams.get(key);
        return p == null ? "" : p.defaultValue();
    }

    public int integer(String key) {
        try { return (int) Math.round(Double.parseDouble(str(key).trim())); }
        catch (NumberFormatException e) { return fallbackInt(key); }
    }

    public double number(String key) {
        try { return Double.parseDouble(str(key).trim()); }
        catch (NumberFormatException e) { return fallbackDouble(key); }
    }

    public boolean flag(String key) { return Boolean.parseBoolean(str(key).trim()); }

    public List<String> list(String key) {
        String v = str(key);
        if (v.isBlank()) return List.of();
        return java.util.Arrays.stream(v.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    private int fallbackInt(String key) {
        FnoBtParams.Param p = FnoBtParams.get(key);
        if (p == null) return 0;
        try { return (int) Math.round(Double.parseDouble(p.defaultValue())); }
        catch (NumberFormatException e) { return 0; }
    }

    private double fallbackDouble(String key) {
        FnoBtParams.Param p = FnoBtParams.get(key);
        if (p == null) return 0;
        try { return Double.parseDouble(p.defaultValue()); }
        catch (NumberFormatException e) { return 0; }
    }
}
