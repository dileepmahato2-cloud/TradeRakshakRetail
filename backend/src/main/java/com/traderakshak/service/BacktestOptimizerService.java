package com.traderakshak.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * Parameter sweep over a strategy, and the comparison report it produces.
 *
 * <p>Runs the same strategy repeatedly across a grid of settings - holding period, and any
 * numeric rule value such as an RSI level or a volume lookback - and ranks the outcomes side by
 * side. The point is to see which setting the result actually depends on: a strategy whose
 * returns barely move across the whole grid is robust, and one that only works at a single
 * combination has been fitted to the sample rather than discovered in it.
 *
 * <h2>Why the grid is capped</h2>
 *
 * <p>Each combination is a full backtest over the requested range. The specification's example
 * grid - five RSI levels, four lookbacks, five holding periods - is a hundred of them, and a
 * careless grid is thousands. The cap refuses the run up front and says what it would have cost,
 * rather than starting work that will time out half way through and leave nothing to show.
 *
 * <h2>What the ranking does not claim</h2>
 *
 * <p>The best row is the best ON THIS SAMPLE. It is reported with the spread across the grid
 * beside it, because a top result that is far better than its neighbours is usually the sample
 * speaking rather than the setting - and that is exactly what someone reading a single "best
 * parameters" line would miss.
 */
@Service
public class BacktestOptimizerService {

    private static final Logger log = LoggerFactory.getLogger(BacktestOptimizerService.class);

    /** Most combinations one request may run. A hundred full backtests is already minutes. */
    static final int MAX_COMBINATIONS = 120;

    /**
     * Axes the engine can substitute into a strategy's rules.
     *
     * <p>Anything outside this set is reported as not applied rather than silently ignored: a
     * sweep over a name nothing reads produces identical rows that read as a strategy
     * insensitive to the setting, which is the opposite of what happened.
     */
    static final Set<String> INJECTABLE = Set.of("holdingDays", "rsiLevel", "volumeLookback");

    private final BacktestEngine backtest;

    public BacktestOptimizerService(BacktestEngine backtest) {
        this.backtest = backtest;
    }

    /** One axis of the sweep: a named setting and the values to try. */
    public record Axis(String name, List<Double> values) {}

    /**
     * Every combination of the axes, in a stable order.
     *
     * <p>Package-private and static so the expansion can be tested without a database - the part
     * most likely to be wrong is the combinatorics, not the backtest call around it.
     */
    static List<Map<String, Double>> expand(List<Axis> axes) {
        List<Map<String, Double>> out = new ArrayList<>();
        if (axes == null || axes.isEmpty()) return out;
        out.add(new LinkedHashMap<>());
        for (Axis axis : axes) {
            if (axis.values() == null || axis.values().isEmpty()) continue;
            List<Map<String, Double>> next = new ArrayList<>(out.size() * axis.values().size());
            for (Map<String, Double> partial : out) {
                for (Double v : axis.values()) {
                    Map<String, Double> combo = new LinkedHashMap<>(partial);
                    combo.put(axis.name(), v);
                    next.add(combo);
                }
            }
            out = next;
        }
        return out;
    }

    /**
     * Run the sweep.
     *
     * @param axes the settings to vary. {@code holdingDays} is applied to the engine directly;
     *             any other axis is reported against its result but not injected into the rules,
     *             which is stated in the response rather than left to be assumed.
     */
    public Map<String, Object> sweep(Long strategyId, String fromDate, String toDate,
                                     double initialCapital, int maxPositions,
                                     double stopLossPct, double targetPct, double brokeragePct,
                                     String universe, List<Axis> axes) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Double>> combos = expand(axes);

        if (combos.isEmpty()) {
            out.put("success", false);
            out.put("message", "No parameters to sweep. Give at least one axis with values.");
            return out;
        }
        if (combos.size() > MAX_COMBINATIONS) {
            out.put("success", false);
            out.put("combinations", combos.size());
            out.put("max_combinations", MAX_COMBINATIONS);
            out.put("message", "That grid is " + combos.size() + " full backtests, over the limit "
                + "of " + MAX_COMBINATIONS + ". Narrow an axis and run again.");
            return out;
        }

        // Which axes this engine can actually apply. An axis it cannot inject is reported as
        // such instead of being silently ignored - a sweep that quietly varies nothing produces
        // a hundred identical rows and looks like a strategy insensitive to its own settings.
        List<String> applied = new ArrayList<>(), notApplied = new ArrayList<>();
        for (Axis a : axes) {
            if (a.values() == null || a.values().isEmpty()) continue;
            if (INJECTABLE.contains(a.name())) applied.add(a.name());
            else notApplied.add(a.name());
        }

        List<Map<String, Object>> results = new ArrayList<>();
        long started = System.currentTimeMillis();
        for (Map<String, Double> combo : combos) {
            int hold = combo.containsKey("holdingDays")
                ? (int) Math.round(combo.get("holdingDays")) : 0;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("parameters", combo);
            // Only the axes the engine can actually substitute are passed down; an unknown name
            // would otherwise look injected while changing nothing.
            Map<String, Double> overrides = new LinkedHashMap<>();
            for (Map.Entry<String, Double> e : combo.entrySet()) {
                if (INJECTABLE.contains(e.getKey()) && !"holdingDays".equals(e.getKey())) {
                    overrides.put(e.getKey(), e.getValue());
                }
            }
            try {
                Map<String, Object> r = backtest.run(strategyId, fromDate, toDate, initialCapital,
                    maxPositions, stopLossPct, targetPct, brokeragePct, universe, hold, overrides);
                Map<String, Object> m = asMap(r.get("metrics"));
                row.put("total_trades", m.get("totalTrades"));
                row.put("win_rate", m.get("winRate"));
                row.put("avg_return_pct", m.get("avgReturnPct"));
                row.put("profit_factor", m.get("profitFactor"));
                row.put("expectancy", m.get("expectancy"));
                row.put("max_drawdown", m.get("maxDrawdown"));
                row.put("sharpe_ratio", m.get("sharpeRatio"));
                row.put("cagr", m.get("cagr"));
                row.put("net_profit_pct", m.get("netProfitPct"));
            } catch (Exception e) {
                // One failing combination must not lose the other ninety-nine.
                row.put("error", e.getMessage());
                log.debug("[Sweep] combination {} failed: {}", combo, e.getMessage());
            }
            results.add(row);
        }

        // Ranked on expectancy - average rupees per trade - rather than win rate, which a
        // strategy can hold high while losing money on the few trades it gets wrong.
        List<Map<String, Object>> ranked = new ArrayList<>(results);
        ranked.sort((a, b) -> Double.compare(d(b.get("expectancy")), d(a.get("expectancy"))));

        List<Double> expectancies = results.stream()
            .filter(r -> r.get("error") == null)
            .map(r -> d(r.get("expectancy"))).toList();

        out.put("success", true);
        out.put("combinations", combos.size());
        out.put("completed", (int) results.stream().filter(r -> r.get("error") == null).count());
        out.put("failed", (int) results.stream().filter(r -> r.get("error") != null).count());
        out.put("elapsed_ms", System.currentTimeMillis() - started);
        out.put("axes_applied", applied);
        out.put("axes_not_applied", notApplied);
        if (!notApplied.isEmpty()) {
            out.put("axes_note", "These axes were reported but not injected into the strategy's "
                + "rules: " + String.join(", ", notApplied) + ". Their rows differ only by label, "
                + "so do not read a flat result across them as the strategy being insensitive to "
                + "them.");
        }
        out.put("results", ranked);
        out.put("best", ranked.isEmpty() ? null : ranked.get(0));
        if (expectancies.size() >= 2) {
            double hi = Collections.max(expectancies), lo = Collections.min(expectancies);
            out.put("expectancy_spread", round2(hi - lo));
            // Said beside the winner on purpose. A best row far above its neighbours is usually
            // the sample, not the setting.
            out.put("robustness_note", round2(hi - lo) > Math.abs(hi) * 0.5
                ? "Results vary widely across the grid, so the best row may be sample-specific."
                : "Results are close across the grid, which is what a robust setting looks like.");
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return o instanceof Map ? (Map<String, Object>) o : Map.of();
    }

    private static double d(Object o) { return o instanceof Number n ? n.doubleValue() : 0; }
    private static double round2(double v) { return Math.round(v * 100.0) / 100.0; }
}
