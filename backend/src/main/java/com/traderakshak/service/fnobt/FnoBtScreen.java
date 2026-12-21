package com.traderakshak.service.fnobt;

import java.util.List;

/**
 * The volume screening of the brief's section 3, with the operators and the look-back configurable.
 *
 * <p>The live scan applies the same three conditions with the comparisons fixed in code:
 * {@code volume > avg20}, {@code volume > prevVolume}, {@code price < prevClose}. Those are the
 * defaults here. Run at the defaults this agrees with the live scan by construction, which is what
 * {@code FnoBtScreenTest} pins - if the two ever disagree, one of them is wrong and the test says so.
 *
 * <p><b>Completed sessions only.</b> The session being judged contributes its own close and volume;
 * the average and the previous-session figures come from sessions before it. On a daily study every
 * figure is a completed session, so the intraday ambiguity the brief raises - today's running total
 * against yesterday's finished one - does not arise. On an hourly study the comparison stays
 * day-against-day for exactly that reason, and the screen says so.
 */
public final class FnoBtScreen {

    private FnoBtScreen() {}

    /** What the screening decided, and the figures behind it, so a reader can check a row. */
    public record Result(boolean qualified, double close, double prevClose, double changePct,
                         double volume, double prevVolume, double avgVolume, double volumeRatio) {}

    /**
     * Judges the session at {@code i} in {@code bars} (oldest first).
     *
     * <p>Returns null when it cannot be judged at all - too little history, or a session with no
     * recorded volume inside the averaging window. A hole is not averaged over: the live scan
     * refuses it too, because an average computed across a missing session is not the average
     * anybody meant.
     */
    public static Result judge(List<FnoBtBars.Bar> bars, int i, FnoBtConfig cfg) {
        int lookback = Math.max(2, cfg.integer("screen.avgVolumePeriod"));
        if (bars == null || i < lookback || i >= bars.size()) return null;

        double sum = 0;
        for (int k = i - lookback; k < i; k++) {
            double v = bars.get(k).volume();
            if (v <= 0) return null;
            sum += v;
        }
        double avg = sum / lookback;

        FnoBtBars.Bar cur = bars.get(i);
        FnoBtBars.Bar prev = bars.get(i - 1);
        double close = cur.close(), volume = cur.volume();
        double prevClose = prev.close(), prevVolume = prev.volume();
        if (close <= 0 || prevClose <= 0 || volume <= 0) return null;

        double reference = switch (cfg.str("screen.priceReference")) {
            case "PREV_OPEN"    -> prev.open();
            case "PREV_HIGH"    -> prev.high();
            case "PREV_LOW"     -> prev.low();
            case "SESSION_OPEN" -> cur.open();
            default             -> prevClose;
        };
        if (reference <= 0) return null;

        boolean anyOf = cfg.flag("screen.anyOf");
        boolean sawEnabled = false, allHold = true, oneHeld = false;

        if (cfg.flag("screen.volVsAvgEnabled")) {
            sawEnabled = true;
            boolean hold = compare(volume, cfg.str("screen.volVsAvgOp"), avg);
            allHold &= hold; oneHeld |= hold;
        }
        if (cfg.flag("screen.volVsPrevEnabled")) {
            sawEnabled = true;
            boolean hold = compare(volume, cfg.str("screen.volVsPrevOp"), prevVolume);
            allHold &= hold; oneHeld |= hold;
        }
        if (cfg.flag("screen.priceVsRefEnabled")) {
            sawEnabled = true;
            boolean hold = compare(close, cfg.str("screen.priceVsRefOp"), reference);
            allHold &= hold; oneHeld |= hold;
        }

        // Every condition switched off screens nothing in - it does not screen everything in. A
        // reader who unticks all three has asked for no screening, and treating that as "all stocks
        // qualify" would run the study over the whole universe without anybody intending it.
        boolean qualified = sawEnabled && (anyOf ? oneHeld : allHold);

        return new Result(qualified, close, prevClose,
            round2((close - prevClose) / prevClose * 100.0),
            volume, prevVolume, Math.round(avg), round2(avg <= 0 ? 0 : volume / avg));
    }

    /** The configurable comparison. An unknown operator is refused rather than guessed. */
    static boolean compare(double left, String op, double right) {
        return switch (op == null ? "" : op.trim().toUpperCase()) {
            case "GT"  -> left > right;
            case "GTE" -> left >= right;
            case "LT"  -> left < right;
            case "LTE" -> left <= right;
            case "EQ"  -> left == right;
            case "NEQ" -> left != right;
            default    -> false;
        };
    }

    static double round2(double v) { return Math.round(v * 100.0) / 100.0; }
}
