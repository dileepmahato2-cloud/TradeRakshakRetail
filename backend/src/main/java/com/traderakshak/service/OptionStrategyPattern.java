package com.traderakshak.service;

import java.util.*;

/**
 * Names the option strategy that one stock's traded contracts of one expiry form on one day, for the
 * Option Strike Price screen. Pure function: nothing here reads the database.
 *
 * <p>The day's rows say which contracts traded, not whether they were bought or written, so a name
 * describes the shape only (which calls and puts at which strikes), never a direction. Two legs of
 * the same type at the same strike cannot happen (one row per contract).
 */
public final class OptionStrategyPattern {

    private OptionStrategyPattern() {}

    /** One traded contract: CE or PE at a strike. */
    public record Leg(String type, double strike) {
        boolean call() { return "CE".equalsIgnoreCase(type); }
    }

    public static String name(Collection<Leg> legs) {
        List<Double> calls = legs.stream().filter(Leg::call).map(Leg::strike).sorted().toList();
        List<Double> puts = legs.stream().filter(l -> !l.call()).map(Leg::strike).sorted().toList();
        int c = calls.size(), p = puts.size();
        if (c + p == 0) return null;
        if (c + p == 1) return c == 1 ? "Single call" : "Single put";
        if (c == 1 && p == 1) return calls.get(0).equals(puts.get(0)) ? "Straddle" : "Strangle";
        if (p == 0) return c == 2 ? "Call spread" : c == 3 ? (evenlySpaced(calls) ? "Call butterfly" : "Call ladder") : c == 4 ? "Call condor" : "Calls at " + c + " strikes";
        if (c == 0) return p == 2 ? "Put spread" : p == 3 ? (evenlySpaced(puts) ? "Put butterfly" : "Put ladder") : p == 4 ? "Put condor" : "Puts at " + p + " strikes";
        if (c == 2 && p == 2) {
            // Puts below calls: a condor when all four strikes differ, a butterfly when they meet in the middle.
            if (puts.get(1).equals(calls.get(0))) return "Iron butterfly";
            if (puts.get(1) < calls.get(0)) return "Iron condor";
            return "Double straddle / strangle";
        }
        if ((c == 2 && p == 1) || (c == 1 && p == 2)) {
            List<Double> pair = c == 2 ? calls : puts;
            double single = c == 2 ? puts.get(0) : calls.get(0);
            if (pair.contains(single)) return c == 2 ? "Straddle with extra call" : "Straddle with extra put";
            return c == 2 ? "Call spread with a put (seagull)" : "Put spread with a call (seagull)";
        }
        return "Multi-leg: " + c + " calls, " + p + " puts";
    }

    private static boolean evenlySpaced(List<Double> s) {
        return Math.abs((s.get(1) - s.get(0)) - (s.get(2) - s.get(1))) < 1e-9;
    }

    /**
     * Adds "strategy" and "legs" to each row: rows are grouped by stock and expiry, and every row of a
     * group carries that group's name. Rows need "stock", "expiry", "option_type" and "strike".
     */
    public static void label(List<Map<String, Object>> rows) {
        Map<String, List<Map<String, Object>>> groups = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) groups.computeIfAbsent(r.get("stock") + "|" + r.get("expiry"), k -> new ArrayList<>()).add(r);
        for (List<Map<String, Object>> g : groups.values()) {
            List<Leg> legs = new ArrayList<>();
            for (Map<String, Object> r : g) {
                Object s = r.get("strike");
                if (s instanceof Number n) legs.add(new Leg(String.valueOf(r.get("option_type")), n.doubleValue()));
            }
            String name = name(legs);
            for (Map<String, Object> r : g) { r.put("strategy", name); r.put("legs", legs.size()); }
        }
    }
}
