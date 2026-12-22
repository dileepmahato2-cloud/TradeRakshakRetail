package com.traderakshak.service.fnobt;

import com.traderakshak.service.BrokerageCalculator;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Walks one stock against one opening rule and one closing rule, and reports the positions it would
 * have taken.
 *
 * <p>The position studied is a <b>short</b>: opened by selling, closed by buying, so it gains when
 * the price falls. Three consequences run through everything below.
 *
 * <ol>
 *   <li><b>Gross is (open - close) x quantity</b>, the reverse of a long.</li>
 *   <li><b>STT lands on the opening leg.</b> On futures STT is charged on the sell leg, and the
 *       sell leg of a short is the one that opens it. Stamp duty is buy-leg only and lands on the
 *       close. A short is not a mirrored long, and treating it as one moves cost between trades.</li>
 *   <li><b>Slippage works against the position on both legs</b> - sold slightly lower than the bar's
 *       open, bought back slightly higher.</li>
 * </ol>
 *
 * <h2>No look-ahead, and no repainting</h2>
 *
 * <p>A rule is judged on a completed bar; the position opens at the <b>open of the next bar</b>.
 * Using the close of the bar that produced the rule would use a price that was not knowable when the
 * rule fired. Where the next bar does not exist - end of range, a gap in the data - no position is
 * opened, and it is not carried forward to the next bar that does exist, because the price in
 * between is unknown.
 *
 * <h2>The same-bar conflict</h2>
 *
 * <p>When several closing reasons fall inside one bar, <b>the worst outcome for the position is
 * taken</b>: if both the protective and the objective level lie within the bar's range, the
 * protective one is assumed to have been reached first. A bar's OHLC does not record the order in
 * which its high and low occurred, so assuming the favourable one is unprovable and flatters every
 * result that contains such a bar. The reader may reorder the other reasons; this rule holds inside
 * whatever order they set.
 */
public final class FnoBtEngine {

    private FnoBtEngine() {}

    /** One simulated position, in the shape {@code fno_bt_trade} stores. */
    public record Trade(String symbol, LocalDate qualifyingDate,
                        LocalDate openDate, LocalTime openTime, double openPrice, double openK, double openD,
                        LocalDate closeDate, LocalTime closeTime, double closePrice, double closeK, double closeD,
                        String closeRule, int holdingBars, int holdingDays, int quantity,
                        double grossPnl, double charges, double netPnl, String outcome)
            implements FnoBtMetrics.Leg {}

    /** Why a position was closed. Carried onto the trade so a reader can see which rule acted. */
    public enum CloseReason { PROTECTIVE, OBJECTIVE, INDICATOR, MAX_HOLD, SESSION_CLOSE, RANGE_END }

    /**
     * Runs one combination over one stock.
     *
     * @param qualifying for each bar index, whether the screening qualified that session; a position
     *                   may only be opened on a bar whose session qualified
     */
    public static List<Trade> run(String symbol, FnoBtIndicator.Series s, boolean[] qualifying,
                                  FnoBtConfig.Rule openRule, FnoBtConfig.Rule closeRule,
                                  FnoBtConfig cfg, BrokerageCalculator charges, LocalDate from, LocalDate to) {
        List<Trade> trades = new ArrayList<>();
        List<FnoBtBars.Bar> bars = s.bars();
        if (bars.isEmpty()) return trades;

        double protectivePct = cfg.number("risk.protectivePct");
        double objectivePct  = cfg.number("risk.objectivePct");
        int maxHoldBars      = cfg.integer("risk.maxHoldBars");
        int maxHoldDays      = cfg.integer("risk.maxHoldDays");
        boolean sessionClose = cfg.flag("risk.sessionCloseOut");
        double slipBps       = cfg.number("risk.slippageBps");
        List<String> priority = cfg.list("risk.closePriority");
        boolean intraday = bars.get(0).time() != null;

        int i = s.firstUsableIndex();
        while (i < bars.size() - 1) {
            FnoBtBars.Bar signalBar = bars.get(i);
            boolean inRange = !signalBar.date().isBefore(from) && !signalBar.date().isAfter(to);
            boolean qualified = qualifying == null || (i < qualifying.length && qualifying[i]);

            if (!inRange || !qualified || !FnoBtRules.holds(openRule, s, i)) { i++; continue; }

            // Open at the NEXT bar's open - the first price knowable after the rule fired.
            int openIdx = i + 1;
            FnoBtBars.Bar openBar = bars.get(openIdx);
            if (openBar.open() <= 0) { i++; continue; }
            // A short is sold: slippage means a slightly WORSE (lower) sale price.
            double openPrice = openBar.open() * (1 - slipBps / 10_000.0);

            int qty = quantity(cfg, openPrice);
            if (qty <= 0) { i++; continue; }

            double protectiveAt = protectivePct > 0 ? openPrice * (1 + protectivePct / 100.0) : Double.NaN;
            double objectiveAt  = objectivePct  > 0 ? openPrice * (1 - objectivePct  / 100.0) : Double.NaN;

            int closeIdx = -1;
            double closePrice = 0;
            CloseReason reason = null;

            for (int j = openIdx; j < bars.size(); j++) {
                FnoBtBars.Bar b = bars.get(j);
                int heldBars = j - openIdx;
                int heldDays = (int) java.time.temporal.ChronoUnit.DAYS.between(openBar.date(), b.date());

                // Each reason's price, worked out before any is chosen, so priority decides and not
                // the order they happen to be written in.
                Double protectivePrice = !Double.isNaN(protectiveAt) && b.high() >= protectiveAt
                    ? protectiveAt : null;
                Double objectivePrice = !Double.isNaN(objectiveAt) && b.low() <= objectiveAt
                    ? objectiveAt : null;
                boolean indicatorSaysClose = j > openIdx && FnoBtRules.holds(closeRule, s, j);
                boolean maxHoldHit = (maxHoldBars > 0 && heldBars >= maxHoldBars)
                                  || (maxHoldDays > 0 && heldDays >= maxHoldDays);
                boolean sessionEnd = intraday && sessionClose && isLastBarOfSession(bars, j);

                // THE CONSERVATIVE RULE. Both levels inside one bar: the protective one is taken,
                // whatever the configured priority says, because the bar cannot tell us which came
                // first and assuming the favourable one would flatter the result.
                if (protectivePrice != null && objectivePrice != null) {
                    closeIdx = j; closePrice = protectivePrice; reason = CloseReason.PROTECTIVE;
                    break;
                }

                CloseReason picked = null;
                double pickedPrice = 0;
                for (String want : priority) {
                    if ("PROTECTIVE".equals(want) && protectivePrice != null) {
                        picked = CloseReason.PROTECTIVE; pickedPrice = protectivePrice; break;
                    }
                    if ("OBJECTIVE".equals(want) && objectivePrice != null) {
                        picked = CloseReason.OBJECTIVE; pickedPrice = objectivePrice; break;
                    }
                    if ("INDICATOR".equals(want) && indicatorSaysClose) {
                        // Closed at the next bar's open, for the same reason a position opens there.
                        if (j + 1 < bars.size() && bars.get(j + 1).open() > 0) {
                            picked = CloseReason.INDICATOR; pickedPrice = bars.get(j + 1).open();
                        }
                        break;
                    }
                    if ("MAX_HOLD".equals(want) && maxHoldHit) {
                        picked = CloseReason.MAX_HOLD; pickedPrice = b.close(); break;
                    }
                    if ("SESSION_CLOSE".equals(want) && sessionEnd) {
                        picked = CloseReason.SESSION_CLOSE; pickedPrice = b.close(); break;
                    }
                }
                if (picked != null) {
                    closeIdx = picked == CloseReason.INDICATOR ? j + 1 : j;
                    closePrice = pickedPrice; reason = picked;
                    break;
                }
            }

            if (closeIdx < 0) {
                // Still open when the data ran out. Closed at the last known price and marked, so it
                // is counted rather than silently dropped - dropping losers that never closed is one
                // of the easiest ways to flatter a backtest.
                closeIdx = bars.size() - 1;
                closePrice = bars.get(closeIdx).close();
                reason = CloseReason.RANGE_END;
            }

            FnoBtBars.Bar closeBar = bars.get(closeIdx);
            // Bought back: slippage means a slightly WORSE (higher) purchase price.
            double exitPrice = closePrice * (1 + slipBps / 10_000.0);

            double gross = (openPrice - exitPrice) * qty;         // short: a fall is a gain
            double cost = charges == null ? 0
                : charges.derivativeCharges(false, BrokerageCalculator.Side.SELL, openPrice, qty).total()
                + charges.derivativeCharges(false, BrokerageCalculator.Side.BUY,  exitPrice, qty).total();
            double net = gross - cost;

            trades.add(new Trade(symbol, signalBar.date(),
                openBar.date(), openBar.time(), round2(openPrice), s.k(i), s.d(i),
                closeBar.date(), closeBar.time(), round2(exitPrice),
                s.usable(closeIdx) ? s.k(closeIdx) : Double.NaN,
                s.usable(closeIdx) ? s.d(closeIdx) : Double.NaN,
                reason.name(), closeIdx - openIdx,
                (int) java.time.temporal.ChronoUnit.DAYS.between(openBar.date(), closeBar.date()),
                qty, round2(gross), round2(cost), round2(net),
                net > 0 ? "WIN" : net < 0 ? "LOSS" : "FLAT"));

            // One position at a time per stock unless the reader allowed more: carry on from the
            // bar after the close, not from the bar after the opening rule.
            i = cfg.flag("cap.allowMultiplePerSymbol") ? i + 1 : Math.max(closeIdx, i + 1);
        }
        return trades;
    }

    /** Quantity from the configured sizing method. Zero means the position is not taken. */
    static int quantity(FnoBtConfig cfg, double price) {
        if (price <= 0) return 0;
        if ("FIXED_QTY".equals(cfg.str("cap.sizingMethod"))) return Math.max(0, cfg.integer("cap.fixedQty"));
        double capital = cfg.number("cap.initialCapital");
        double pct = cfg.number("cap.perTradePct");
        if (capital <= 0 || pct <= 0) return 0;
        return (int) Math.floor(capital * pct / 100.0 / price);
    }

    /** The last bar of its trading day, which is where a session close-out acts. */
    static boolean isLastBarOfSession(List<FnoBtBars.Bar> bars, int i) {
        if (i < 0 || i >= bars.size()) return false;
        if (i == bars.size() - 1) return true;
        return !bars.get(i + 1).date().equals(bars.get(i).date());
    }

    static double round2(double v) { return Math.round(v * 100.0) / 100.0; }
}
