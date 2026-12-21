package com.traderakshak.service.fnobt;

import java.util.List;

/**
 * Whether a rule is satisfied on a given bar.
 *
 * <p>Every rule is judged on a <b>completed</b> bar, and a crossing needs the bar before it to sit
 * on the other side of the level. That is what makes the rule unable to repaint: once bar {@code i}
 * has closed, whether it crossed is settled and cannot change when bar {@code i+1} arrives.
 *
 * <p>The guard - "both above 60" in the brief's section 5B - is tested on the <b>current</b> bar
 * for both lines. A crossover that happens while the pair is below the guard is not the condition
 * the reader asked for.
 */
public final class FnoBtRules {

    private FnoBtRules() {}

    /**
     * Is {@code rule} satisfied at bar {@code i}? False whenever it cannot be told - no previous
     * bar, a value still inside warm-up, or an operator the catalogue does not publish. A rule that
     * cannot be judged is never treated as satisfied: the opposite would open positions on the
     * strength of missing data.
     */
    public static boolean holds(FnoBtConfig.Rule rule, FnoBtIndicator.Series s, int i) {
        if (rule == null || !s.usable(i)) return false;

        double left = value(rule.left(), s, i);
        if (Double.isNaN(left)) return false;

        boolean crossing = rule.operator().startsWith("CROSSES_");
        double right = rightValue(rule, s, i);
        if (Double.isNaN(right)) return false;

        if (rule.guard() != null) {
            // Both lines must be beyond the guard on this bar for the crossover to count.
            double k = s.k(i), d = s.d(i);
            if (Double.isNaN(k) || Double.isNaN(d)) return false;
            if (k <= rule.guard() || d <= rule.guard()) return false;
        }

        if (!crossing) {
            return switch (rule.operator()) {
                case "GREATER_THAN" -> left > right;
                case "LESS_THAN"    -> left < right;
                default             -> false;
            };
        }

        if (i == 0 || !s.usable(i - 1)) return false;
        double prevLeft = value(rule.left(), s, i - 1);
        double prevRight = rightValue(rule, s, i - 1);
        if (Double.isNaN(prevLeft) || Double.isNaN(prevRight)) return false;

        return switch (rule.operator()) {
            case "CROSSES_ABOVE" -> prevLeft <= prevRight && left > right;
            case "CROSSES_BELOW" -> prevLeft >= prevRight && left < right;
            default              -> false;
        };
    }

    private static double rightValue(FnoBtConfig.Rule rule, FnoBtIndicator.Series s, int i) {
        String r = rule.right();
        if (r == null || r.isBlank() || "LEVEL".equals(r))
            return rule.level() == null ? Double.NaN : rule.level();
        return value(r, s, i);
    }

    private static double value(String operand, FnoBtIndicator.Series s, int i) {
        if (operand == null) return Double.NaN;
        return switch (operand.trim().toUpperCase()) {
            case "K" -> s.k(i);
            case "D" -> s.d(i);
            default  -> Double.NaN;
        };
    }

    /**
     * Whether a set of rules is satisfied, honouring each group's any/all and combining the groups
     * by {@code anyOfGroups}. An empty set is NOT satisfied - no rule means no reason to act.
     */
    public static boolean anySatisfied(List<FnoBtConfig.Rule> rules, FnoBtIndicator.Series s, int i,
                                       boolean anyOfGroups) {
        if (rules == null || rules.isEmpty()) return false;
        java.util.Map<Integer, List<FnoBtConfig.Rule>> byGroup = new java.util.TreeMap<>();
        for (FnoBtConfig.Rule r : rules) byGroup.computeIfAbsent(r.group(), g -> new java.util.ArrayList<>()).add(r);

        boolean allGroups = true, oneGroup = false;
        for (List<FnoBtConfig.Rule> group : byGroup.values()) {
            boolean anyOf = group.get(0).anyOf();
            boolean groupHolds = anyOf
                ? group.stream().anyMatch(r -> holds(r, s, i))
                : group.stream().allMatch(r -> holds(r, s, i));
            allGroups &= groupHolds;
            oneGroup |= groupHolds;
        }
        return anyOfGroups ? oneGroup : allGroups;
    }
}
