package com.traderakshak.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.TreeMap;
import java.util.function.Predicate;

/**
 * F&amp;O Volume Sell Signals, conditions 4 and 5: Stochastic RSI (14, 28, 3, 3) %K crossing below
 * %D on the latest completed candle, with both lines above {@value #OVERBOUGHT} on that candle.
 * Pure functions; conditions 1-3 stay in {@link FnoVolumeSellService#evaluate}.
 *
 * <p>The formula is {@link TechnicalIndicatorEngine#stochasticRsi(List, int, int, int, int)}, the
 * one the Eligible section uses. This class decides which candles may be fed to it.
 */
final class FnoStochSellRules {

    private FnoStochSellRules() {}

    static final int RSI_PERIOD = 14;
    static final int STOCH_PERIOD = 28;
    static final int SMOOTH_K = 3;
    static final int SMOOTH_D = 3;
    static final double OVERBOUGHT = 80.0;
    /** A vendor's newest bar is still being written in the seconds after it closes. */
    static final int SETTLE_SECONDS = 60;

    static final LocalTime OPEN = LocalTime.of(9, 15);
    static final LocalTime CLOSE = LocalTime.of(15, 30);

    /**
     * The candle widths judged. {@code minBars} is more than the formula's 47: Wilder's RSI still
     * remembers where it was started, and these counts leave under 1% of that in the oldest RSI used.
     */
    enum Timeframe {
        HOUR("60", "1 hour", 150), DAILY("DAILY", "Daily", 100);

        final String key;
        final String label;
        final int minBars;

        Timeframe(String key, String label, int minBars) {
            this.key = key;
            this.label = label;
            this.minBars = minBars;
        }

        static Timeframe of(String v) {
            for (Timeframe t : values()) if (t.key.equalsIgnoreCase(v == null ? "" : v.trim())) return t;
            return HOUR;
        }

        LocalDateTime endOf(LocalDateTime start) {
            LocalDateTime close = start.toLocalDate().atTime(CLOSE);
            if (this == DAILY) return close;
            LocalDateTime end = start.plusMinutes(60);
            return end.isAfter(close) ? close : end;      // the 15:15 bar is fifteen minutes long
        }

        int barsPerSession() { return this == DAILY ? 1 : 7; }
    }

    record Bar(LocalDateTime start, double close) {}

    /** %K and %D on the latest completed candle and on the one before it, unrounded. */
    record Reading(double k, double d, double kPrev, double dPrev, LocalDateTime candleStart, LocalDateTime candleEnd) {
        /** Condition 4. */
        boolean bearishCross() { return kPrev >= dPrev && k < d; }
        /** Condition 5. */
        boolean overbought() { return k > OVERBOUGHT && d > OVERBOUGHT; }
        boolean qualifies() { return bearishCross() && overbought(); }
    }

    /** A reading, or the reason there is none. */
    record Result(Reading reading, String reason) {
        static Result none(String reason) { return new Result(null, reason); }
    }

    /** Session bars that have finished by {@code now}, oldest first, one per start time. */
    static List<Bar> completed(Collection<Bar> bars, Timeframe tf, LocalDateTime now) {
        TreeMap<LocalDateTime, Bar> out = new TreeMap<>();
        for (Bar b : bars) {
            if (b == null || b.start() == null || !(b.close() > 0)) continue;
            if (tf == Timeframe.HOUR) {
                LocalTime t = b.start().toLocalTime();
                if (t.isBefore(OPEN) || !t.isBefore(CLOSE)) continue;        // pre-open, evening session
            }
            if (tf.endOf(b.start()).plusSeconds(SETTLE_SECONDS).isAfter(now)) continue;   // still forming
            out.put(b.start(), b);
        }
        return new ArrayList<>(out.values());
    }

    /** Start of the newest one-hour candle that must exist by {@code now}. */
    static LocalDateTime newestHour(LocalDateTime now, Predicate<LocalDate> tradingDay) {
        LocalDateTime t = now.minusSeconds(SETTLE_SECONDS);
        LocalDate d = t.toLocalDate();
        if (tradingDay.test(d)) {
            LocalDateTime best = null;
            for (LocalDateTime s = d.atTime(OPEN); s.toLocalTime().isBefore(CLOSE); s = s.plusHours(1))
                if (!Timeframe.HOUR.endOf(s).isAfter(t)) best = s;
            if (best != null) return best;
        }
        return previousTradingDay(d, tradingDay).atTime(15, 15);
    }

    static LocalDate previousTradingDay(LocalDate day, Predicate<LocalDate> tradingDay) {
        LocalDate d = day.minusDays(1);
        for (int i = 0; i < 15 && !tradingDay.test(d); i++) d = d.minusDays(1);
        return d;
    }

    /**
     * The newest unbroken run of bars: walking back, it stops at the first session missing from the
     * middle. With {@code allSlots} it also stops at a session with bars missing, which is how a
     * feed that dropped out for an hour shows up in stored candles.
     */
    static List<Bar> unbrokenTail(List<Bar> bars, Timeframe tf, boolean allSlots, Predicate<LocalDate> tradingDay) {
        if (bars.isEmpty()) return bars;
        LocalDate newest = bars.get(bars.size() - 1).start().toLocalDate();
        int from = bars.size();
        LocalDate later = null;
        while (from > 0) {
            LocalDate d = bars.get(from - 1).start().toLocalDate();
            int i = from - 1;
            while (i > 0 && bars.get(i - 1).start().toLocalDate().equals(d)) i--;
            if (later != null) {
                boolean gap = false;
                for (LocalDate x = d.plusDays(1); x.isBefore(later); x = x.plusDays(1)) if (tradingDay.test(x)) { gap = true; break; }
                if (gap) break;
            }
            if (allSlots && tf == Timeframe.HOUR) {
                int expected = d.equals(newest)
                    ? (int) java.time.Duration.between(d.atTime(OPEN), bars.get(from - 1).start()).toHours() + 1
                    : tf.barsPerSession();
                if (from - i < expected) break;
            }
            from = i;
            later = d;
        }
        return bars.subList(from, bars.size());
    }

    /** A bar-to-bar move no F&amp;O stock makes by trading: an unadjusted split, bonus or demerger. */
    static boolean priceStep(double before, double after) {
        if (before <= 0 || after <= 0) return false;
        double r = after / before;
        return r < 0.70 || r > 1.45;
    }

    /**
     * Reads the indicator on completed candles only.
     *
     * @param mustReach start of the candle that has to be the newest one; null to accept the newest given
     * @param allSlots  true for candles the application stored itself, see {@link #unbrokenTail}
     */
    static Result read(TechnicalIndicatorEngine engine, Collection<Bar> bars, Timeframe tf, LocalDateTime now,
                       LocalDateTime mustReach, boolean allSlots, Predicate<LocalDate> tradingDay) {
        List<Bar> done = completed(bars, tf, now);
        if (done.isEmpty()) return Result.none("no completed candles");
        Bar last = done.get(done.size() - 1);
        if (mustReach != null && !last.start().equals(mustReach)) return Result.none("latest completed candle not available yet");
        List<Bar> run = unbrokenTail(done, tf, allSlots, tradingDay);
        // An unadjusted split reads as a crash in RSI, so the series starts after the newest one.
        int from = Math.max(0, run.size() - 300);
        boolean step = false;
        for (int i = from + 1; i < run.size(); i++)
            if (priceStep(run.get(i - 1).close(), run.get(i).close())) { from = i; step = true; }
        if (run.size() - from < tf.minBars)
            return Result.none(step ? "price step that looks like a split or bonus" : "fewer than " + tf.minBars + " unbroken candles");
        List<Double> closes = new ArrayList<>(run.size() - from);
        for (Bar b : run.subList(from, run.size())) closes.add(b.close());
        double[] r = engine.stochasticRsi(closes, RSI_PERIOD, STOCH_PERIOD, SMOOTH_K, SMOOTH_D);
        if (r == null) return Result.none("RSI did not move");
        return new Result(new Reading(r[0], r[1], r[2], r[3], last.start(), tf.endOf(last.start())), null);
    }
}
