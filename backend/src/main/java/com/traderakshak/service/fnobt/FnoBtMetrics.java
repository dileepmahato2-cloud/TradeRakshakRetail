package com.traderakshak.service.fnobt;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;

/**
 * The sixteen figures of the brief's section 11, plus the in-sample / out-of-sample split.
 *
 * <p>Two choices are deliberate and visible on screen.
 *
 * <p><b>Profit factor is null, never infinity.</b> A combination with no losing trade has no profit
 * factor - the ratio's denominator is zero, not small. Printing a huge number invites someone to
 * sort by it and crown a combination that took three trades. Null sorts last and reads as "not
 * enough to say".
 *
 * <p><b>Drawdown is measured on closing order.</b> The equity curve is built by closing time, since
 * that is when a position's result is known. Building it on opening order would put a loss before
 * the gain that preceded it in reality.
 */
public final class FnoBtMetrics {

    private FnoBtMetrics() {}

    /**
     * The only parts of a trade the figures are computed from. A study's grid can produce hundreds
     * of thousands of trades, far too many to hold at once, so they are written as they are produced
     * and read back one combination at a time through this narrow view. Declaring the view instead of
     * passing a whole trade keeps a future figure from quietly reading a field the reader never
     * filled: anything not listed here is simply not available.
     */
    public interface Leg {
        LocalDate openDate();
        LocalDate closeDate();
        java.time.LocalTime closeTime();
        int holdingBars();
        int holdingDays();
        double netPnl();
        double charges();
    }

    /** Every figure the screen and the export show for one combination. */
    public record Summary(int totalTrades, int winningTrades, int losingTrades, Double winRatePct,
                          double grossProfit, double grossLoss, double netProfit,
                          Double avgProfitPerWin, Double avgLossPerLoss, Double profitFactor,
                          Double riskReward, double maxDrawdown,
                          Double avgHoldingBars, Double avgHoldingDays,
                          int maxConsecWins, int maxConsecLosses, double totalCharges,
                          Double inSampleNet, Integer inSampleTrades,
                          Double outSampleNet, Integer outSampleTrades) {}

    public static Summary of(List<? extends Leg> trades, LocalDate from, LocalDate to) {
        if (trades == null || trades.isEmpty())
            return new Summary(0, 0, 0, null, 0, 0, 0, null, null, null, null, 0,
                null, null, 0, 0, 0, null, 0, null, 0);

        List<? extends Leg> ordered = trades.stream()
            .sorted(Comparator.comparing((Leg t) ->
                t.closeDate() == null ? t.openDate() : t.closeDate())
                .thenComparing(t -> t.closeTime() == null ? java.time.LocalTime.MIN : t.closeTime()))
            .toList();

        int wins = 0, losses = 0;
        double grossProfit = 0, grossLoss = 0, net = 0, chargeTotal = 0;
        double sumWin = 0, sumLoss = 0, sumBars = 0, sumDays = 0;
        int maxWinStreak = 0, maxLossStreak = 0, winStreak = 0, lossStreak = 0;
        double equity = 0, peak = 0, maxDd = 0;

        for (Leg t : ordered) {
            net += t.netPnl();
            chargeTotal += t.charges();
            sumBars += t.holdingBars();
            sumDays += t.holdingDays();
            if (t.netPnl() > 0) {
                wins++; grossProfit += t.netPnl(); sumWin += t.netPnl();
                winStreak++; lossStreak = 0;
            } else if (t.netPnl() < 0) {
                losses++; grossLoss += -t.netPnl(); sumLoss += -t.netPnl();
                lossStreak++; winStreak = 0;
            } else {
                winStreak = 0; lossStreak = 0;
            }
            maxWinStreak = Math.max(maxWinStreak, winStreak);
            maxLossStreak = Math.max(maxLossStreak, lossStreak);

            equity += t.netPnl();
            peak = Math.max(peak, equity);
            maxDd = Math.max(maxDd, peak - equity);
        }

        int n = ordered.size();
        Double avgWin = wins > 0 ? round2(sumWin / wins) : null;
        Double avgLoss = losses > 0 ? round2(sumLoss / losses) : null;
        Double pf = grossLoss > 0 ? round2(grossProfit / grossLoss) : null;
        Double rr = avgWin != null && avgLoss != null && avgLoss > 0 ? round2(avgWin / avgLoss) : null;

        // The halfway date by calendar, so the split does not move when trades cluster.
        LocalDate mid = from != null && to != null
            ? from.plusDays(java.time.temporal.ChronoUnit.DAYS.between(from, to) / 2)
            : null;
        double inNet = 0, outNet = 0;
        int inN = 0, outN = 0;
        if (mid != null) {
            for (Leg t : ordered) {
                boolean early = t.openDate() != null && !t.openDate().isAfter(mid);
                if (early) { inNet += t.netPnl(); inN++; } else { outNet += t.netPnl(); outN++; }
            }
        }

        return new Summary(n, wins, losses, round2(100.0 * wins / n),
            round2(grossProfit), round2(grossLoss), round2(net),
            avgWin, avgLoss, pf, rr, round2(maxDd),
            round2(sumBars / n), round2(sumDays / n),
            maxWinStreak, maxLossStreak, round2(chargeTotal),
            mid == null ? null : round2(inNet), mid == null ? null : inN,
            mid == null ? null : round2(outNet), mid == null ? null : outN);
    }

    static double round2(double v) { return Math.round(v * 100.0) / 100.0; }
}
