package com.traderakshak.service.fnobt;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The opening and closing rule sets the brief names as defaults, generated rather than typed.
 *
 * <p>Sections 5 and 6 list %K crossing below 80, 70, 60, 50, 40, 30 and crossing above 20, 30, 40,
 * 50, 60, 70, plus the crossover forms. Writing them out by hand would be twenty-four near-identical
 * literals, and the levels would then live in the code - which the brief forbids. They are produced
 * from the level lists below, so changing an offered level is one number.
 *
 * <p>These are what the screen offers as ticked by default. The reader may untick any, edit the
 * levels, or add rules of their own; nothing here is a limit on what can be built.
 */
public final class FnoBtRuleDefaults {

    private FnoBtRuleDefaults() {}

    /** Levels %K is offered as crossing DOWN through, to open. The brief's section 5A. */
    public static final List<Double> OPEN_LEVELS = List.of(80.0, 70.0, 60.0, 50.0, 40.0, 30.0);

    /** Levels %K is offered as crossing UP through, to close. The brief's section 6A. */
    public static final List<Double> CLOSE_LEVELS = List.of(20.0, 30.0, 40.0, 50.0, 60.0, 70.0);

    /** Level-based opening rules, then the %K-below-%D crossovers guarded by the same levels. */
    public static List<Map<String, Object>> openRules() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (double lv : OPEN_LEVELS) out.add(rule("OPEN", "K", "CROSSES_BELOW", "LEVEL", lv, null));
        // Section 5B: %K crosses below %D while both are above the level.
        for (double lv : OPEN_LEVELS) out.add(rule("OPEN", "K", "CROSSES_BELOW", "D", null, lv));
        return out;
    }

    /** Level-based closing rules, then the two crossover forms of section 6B. */
    public static List<Map<String, Object>> closeRules() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (double lv : CLOSE_LEVELS) out.add(rule("CLOSE", "K", "CROSSES_ABOVE", "LEVEL", lv, null));
        out.add(rule("CLOSE", "K", "CROSSES_ABOVE", "D", null, null));
        out.add(rule("CLOSE", "K", "CROSSES_BELOW", "D", null, null));
        return out;
    }

    static Map<String, Object> rule(String side, String left, String op, String right,
                                    Double level, Double guard) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("side", side);
        m.put("left", left);
        m.put("operator", op);
        m.put("right", right);
        m.put("level", level);
        m.put("guard", guard);
        m.put("group", 0);
        m.put("anyOf", false);
        m.put("enabled", true);
        m.put("label", new FnoBtConfig.Rule(side, left, op, right, level, guard, 0, false, true, null).describe());
        return m;
    }
}
