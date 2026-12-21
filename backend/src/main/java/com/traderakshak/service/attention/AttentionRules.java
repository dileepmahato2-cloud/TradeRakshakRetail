package com.traderakshak.service.attention;

import java.util.List;
import java.util.Map;

/**
 * The arithmetic behind the three Attention Alert rules, with no database and no Spring in sight,
 * so each one can be tested on a hand-written list of closes.
 *
 * <p>Every look-back is counted in TRADING days. The caller hands in closes that are already one
 * per trading session, oldest first, so "5 trading days ago" is simply five places back - weekends
 * and NSE holidays never entered the list.
 */
public final class AttentionRules {

    private AttentionRules() {}

    /**
     * How far past a threshold a figure must be before it counts as past it.
     *
     * <p>Not a tolerance for sloppiness: 102 / 100 - 1 is 2.0000000000000018 in binary floating
     * point, so a stock that moved EXACTLY the threshold was being reported as having moved more
     * than it. The rules are written as "above 2%" and "below 15%", and a figure sitting on the
     * line is neither. A thousandth of a basis point is far below any move anyone can act on.
     */
    private static final double EPS = 1e-9;

    /** A rule's finding about one stock: the figure and the words that go with it. */
    public record Hit(double value, String text) {}

    /**
     * Rule 1 - the return over {@code periodDays} trading days is ABOVE {@code thresholdPct}.
     *
     * <p>Needs periodDays + 1 closes: the one being judged and the one it is measured against.
     */
    public static Hit weeklyReturn(List<Double> closes, int periodDays, double thresholdPct) {
        if (closes == null || closes.size() < periodDays + 1 || periodDays < 1) return null;
        double now = closes.get(closes.size() - 1);
        double then = closes.get(closes.size() - 1 - periodDays);
        if (!(then > 0) || !(now > 0)) return null;
        double pct = (now / then - 1) * 100;
        if (pct <= thresholdPct + EPS) return null;
        return new Hit(pct, sign(pct) + fmt(pct) + "% in " + periodDays + " trading days");
    }

    /**
     * Rule 2 - the return over {@code periodDays} trading days is BELOW {@code targetPct}.
     *
     * <p>{@code fromPrice} is the price the return is measured from: a holding's average price
     * when the stock has been held at least that long, otherwise the close that many sessions ago.
     * A rolling return is only meaningful once the full look-back exists, so a shorter list is no
     * finding rather than a finding against a shorter window.
     */
    public static Hit targetMissed(List<Double> closes, Double fromPrice, int periodDays, double targetPct) {
        if (closes == null || closes.isEmpty() || periodDays < 1) return null;
        double now = closes.get(closes.size() - 1);
        Double then = fromPrice;
        if (then == null) {
            if (closes.size() < periodDays + 1) return null;
            then = closes.get(closes.size() - 1 - periodDays);
        }
        if (!(then > 0) || !(now > 0)) return null;
        double pct = (now / then - 1) * 100;
        if (pct >= targetPct - EPS) return null;
        return new Hit(pct, sign(pct) + fmt(pct) + "% over " + periodDays + " trading days");
    }

    /**
     * Rule 3, basis CLOSES - the last {@code count} sessions each closed below the one before.
     *
     * <p>Counts the run that ENDS at the newest close, because a run that ended a month ago is not
     * something to put in front of a reader today.
     */
    public static Hit downCloses(List<Double> closes, int count) {
        if (closes == null || count < 1 || closes.size() < count + 1) return null;
        int run = 0;
        for (int i = closes.size() - 1; i > 0 && run < count; i--) {
            double a = closes.get(i), b = closes.get(i - 1);
            if (!(a > 0) || !(b > 0) || a >= b) break;
            run++;
        }
        if (run < count) return null;
        return new Hit(run, run + " sessions in a row closed lower");
    }

    /**
     * Rule 3, basis TRADES - the newest {@code count} closed trades in this stock all lost money.
     *
     * <p>{@code netPnlNewestFirst} is the net profit or loss of each closed trade, newest first.
     */
    public static Hit losingTrades(List<Double> netPnlNewestFirst, int count) {
        if (netPnlNewestFirst == null || count < 1 || netPnlNewestFirst.size() < count) return null;
        for (int i = 0; i < count; i++) {
            Double p = netPnlNewestFirst.get(i);
            if (p == null || p >= 0) return null;
        }
        return new Hit(count, count + " closed trades in a row went against you");
    }

    /** Applies one rule to one stock and returns the finding, or null. */
    public static Hit apply(String ruleKey, Map<String, Object> rule, List<Double> closes,
                            Double fromPrice, List<Double> netPnlNewestFirst) {
        int period = num(rule.get("period_days"), 0);
        double threshold = dbl(rule.get("threshold_pct"), 0);
        int lossCount = num(rule.get("loss_count"), 0);
        String basis = String.valueOf(rule.getOrDefault("basis", "TRADES"));
        return switch (ruleKey) {
            case "WEEKLY_RETURN" -> weeklyReturn(closes, period, threshold);
            case "RETURN_TARGET_MISSED" -> targetMissed(closes, fromPrice, period, threshold);
            case "CONSECUTIVE_LOSSES" -> "CLOSES".equals(basis)
                ? downCloses(closes, lossCount)
                : losingTrades(netPnlNewestFirst, lossCount);
            default -> null;
        };
    }

    private static String sign(double v) { return v >= 0 ? "+" : "\u2212"; }
    private static String fmt(double v) { return String.format("%.2f", Math.abs(v)); }

    static int num(Object o, int dflt) { return o instanceof Number n ? n.intValue() : dflt; }
    static double dbl(Object o, double dflt) { return o instanceof Number n ? n.doubleValue() : dflt; }
}
