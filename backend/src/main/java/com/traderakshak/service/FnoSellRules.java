package com.traderakshak.service;

import com.traderakshak.broker.BrokerModels.OptionLeg;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

/**
 * The SECONDARY layer of F&amp;O Volume Sell Signals. Pure functions, no I/O.
 *
 * <p>The existing rule in {@link FnoVolumeSellService#evaluate} decides whether a stock is a
 * signal; nothing here can add, remove or change one. These functions only describe a signal the
 * existing rule already produced: an OI buildup tag, a 0-100 confidence score with a pass/fail
 * checklist, a suggested put, a trade plan and, later, its outcome. The one function that can
 * hide a signal, {@link #strictFilter}, returns the list untouched unless Strict mode is on.
 *
 * <p>A check whose data is missing is NA: it scores nothing either way, and is never guessed.
 */
public final class FnoSellRules {

    private FnoSellRules() {}

    // ── Settings ─────────────────────────────────────────────────────────────

    /**
     * Every point and threshold, editable in System Settings (category FNO_VOLUME_SELL). The
     * defaults are the spec's numbers.
     */
    public record Config(
        double neutralOiPct,
        int base, int ptsShortBuildup, int ptsLongUnwinding, int ptsShortCovering,
        double volumeMultiple, int ptsVolume,
        int ptsBelowVwap, int ptsBelowLow, int ptsBelowEma, int emaPeriod,
        int ptsIndexFalling, int ptsOptionChain, int ptsNextCandle, int candleMinutes,
        int penaltyTiming, int openingMinutes, int closingMinutes, int penaltyEvent, boolean marketWideEvents,
        int strongMin, int moderateMin,
        int peMinScore, double deltaMin, double deltaMax, int minDaysToExpiry, double ivPctMax,
        double maxSpreadPct, double minOiLots, double minVolumeLots, double maxThetaPct, int ivMinHistory,
        double rrMin, int swingLookback, int maxHoldDays) {

        public static Config defaults() {
            return new Config(3.0,
                50, 15, 8, -20,
                1.5, 0,
                5, 5, 5, 20,
                5, 5, 5, 15,
                -5, 15, 30, -10, true,
                75, 60,
                60, 0.45, 0.60, 2, 60.0,
                1.0, 50, 10, 5.0, 20,
                2.0, 3, 3);
        }

        /** Reads each value through {@code get(key, default)}; a missing or bad setting keeps the default. */
        public static Config from(java.util.function.BiFunction<String, Double, Double> get) {
            Config d = defaults();
            Function<String, Double> g = k -> get.apply("fno.sell." + k, null);
            return new Config(
                dbl(g, "buildup.neutral_oi_pct", d.neutralOiPct),
                i(g, "score.base", d.base), i(g, "score.short_buildup", d.ptsShortBuildup),
                i(g, "score.long_unwinding", d.ptsLongUnwinding), i(g, "score.short_covering", d.ptsShortCovering),
                dbl(g, "volume.multiple", d.volumeMultiple), i(g, "score.volume", d.ptsVolume),
                i(g, "score.below_vwap", d.ptsBelowVwap), i(g, "score.below_low", d.ptsBelowLow),
                i(g, "score.below_ema", d.ptsBelowEma), i(g, "ema.period", d.emaPeriod),
                i(g, "score.index_falling", d.ptsIndexFalling), i(g, "score.option_chain", d.ptsOptionChain),
                i(g, "score.next_candle", d.ptsNextCandle), i(g, "candle.minutes", d.candleMinutes),
                i(g, "penalty.timing", d.penaltyTiming), i(g, "timing.opening_minutes", d.openingMinutes),
                i(g, "timing.closing_minutes", d.closingMinutes), i(g, "penalty.event", d.penaltyEvent),
                dbl(g, "event.market_wide", d.marketWideEvents ? 1 : 0) > 0,
                i(g, "label.strong_min", d.strongMin), i(g, "label.moderate_min", d.moderateMin),
                i(g, "pe.min_score", d.peMinScore), dbl(g, "pe.delta_min", d.deltaMin), dbl(g, "pe.delta_max", d.deltaMax),
                i(g, "pe.min_days_to_expiry", d.minDaysToExpiry), dbl(g, "pe.iv_percentile_max", d.ivPctMax),
                dbl(g, "pe.max_spread_pct", d.maxSpreadPct), dbl(g, "pe.min_oi_lots", d.minOiLots),
                dbl(g, "pe.min_volume_lots", d.minVolumeLots), dbl(g, "pe.max_theta_pct", d.maxThetaPct),
                i(g, "pe.iv_min_history", d.ivMinHistory),
                dbl(g, "plan.rr_min", d.rrMin), i(g, "plan.swing_lookback", d.swingLookback),
                i(g, "outcome.max_hold_days", d.maxHoldDays));
        }

        private static double dbl(Function<String, Double> g, String k, double def) {
            Double v = g.apply(k);
            return v == null || v.isNaN() ? def : v;
        }

        private static int i(Function<String, Double> g, String k, int def) {
            return (int) Math.round(dbl(g, k, def));
        }
    }

    // ── 1. OI buildup ────────────────────────────────────────────────────────

    public enum Buildup {
        SHORT_BUILDUP("Short buildup"), LONG_UNWINDING("Long unwinding"), LONG_BUILDUP("Long buildup"),
        SHORT_COVERING("Short covering"), NEUTRAL("Neutral"), UNKNOWN("Unknown");

        public final String label;
        Buildup(String label) { this.label = label; }
    }

    /**
     * From the futures price change and OI change, both in percent. OI moving less than
     * {@code neutralOiPct} either way is Neutral, as is an unchanged price. Missing data is UNKNOWN.
     */
    public static Buildup buildup(Double futPriceChgPct, Double oiChgPct, double neutralOiPct) {
        if (futPriceChgPct == null || oiChgPct == null || futPriceChgPct.isNaN() || oiChgPct.isNaN()) return Buildup.UNKNOWN;
        if (Math.abs(oiChgPct) < neutralOiPct || futPriceChgPct == 0) return Buildup.NEUTRAL;
        boolean priceUp = futPriceChgPct > 0, oiUp = oiChgPct > 0;
        if (priceUp) return oiUp ? Buildup.LONG_BUILDUP : Buildup.SHORT_COVERING;
        return oiUp ? Buildup.SHORT_BUILDUP : Buildup.LONG_UNWINDING;
    }

    public static Double pctChange(Double now, Double before) {
        if (now == null || before == null || before <= 0) return null;
        return round2((now - before) / before * 100.0);
    }

    // ── 2. Confidence score and checklist ────────────────────────────────────

    public enum Status { PASS, FAIL, NA }

    /** One line of the checklist. {@code points} is what it added (0 for FAIL and NA unless a penalty). */
    public record Check(String key, String label, Status status, int points, String detail) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", key);
            m.put("label", label);
            m.put("status", status.name());
            m.put("points", points);
            m.put("detail", detail);
            return m;
        }
    }

    /** Everything the score reads. A null is data that was not available. */
    public record ScoreInputs(
        Buildup buildup, Double futPriceChgPct, Double futOiChgPct,
        double price, Double vwap, Double prevDayLow, Double openingRangeLow, Double ema,
        double volume, double avgVolume20,
        Double niftyChgPct, Double sectorChgPct, String sectorIndex,
        Double callOiChange, Double putOiChange,
        Boolean nextCandleValid, LocalTime firstSeen,
        Boolean eventDay, String eventNote) {}

    public record ScoreResult(int score, String label, List<Check> checks) {}

    /** Keys of the checklist, in display order. Also the Strict-mode filter and stats vocabulary. */
    public static final List<String> CHECK_KEYS = List.of(
        "BUILDUP", "VOLUME", "VWAP", "BELOW_LOW", "EMA", "INDEX", "OPTION_OI", "NEXT_CANDLE", "TIMING", "EVENT");

    public static ScoreResult score(ScoreInputs in, Config c) {
        List<Check> checks = new ArrayList<>();
        int total = c.base();

        // Buildup
        Buildup b = in.buildup() == null ? Buildup.UNKNOWN : in.buildup();
        String bDetail = in.futPriceChgPct() == null || in.futOiChgPct() == null
            ? "Futures price or OI change not available"
            : "Futures " + signed(in.futPriceChgPct()) + "%, OI " + signed(in.futOiChgPct()) + "%";
        switch (b) {
            case SHORT_BUILDUP -> checks.add(new Check("BUILDUP", "Short buildup", Status.PASS, c.ptsShortBuildup(), bDetail));
            case LONG_UNWINDING -> checks.add(new Check("BUILDUP", "Long unwinding", Status.PASS, c.ptsLongUnwinding(), bDetail));
            case SHORT_COVERING -> checks.add(new Check("BUILDUP", "Short covering (against sell)", Status.FAIL, c.ptsShortCovering(), bDetail));
            case LONG_BUILDUP -> checks.add(new Check("BUILDUP", "Long buildup", Status.FAIL, 0, bDetail));
            case NEUTRAL -> checks.add(new Check("BUILDUP", "Neutral OI", Status.FAIL, 0, bDetail));
            default -> checks.add(new Check("BUILDUP", "OI buildup", Status.NA, 0, bDetail));
        }

        // Volume (the existing rule already requires volume > the 20-day average, so 0 points by default)
        if (in.avgVolume20() > 0) {
            double x = in.volume() / in.avgVolume20();
            boolean ok = x >= c.volumeMultiple();
            checks.add(new Check("VOLUME", "Volume >= " + c.volumeMultiple() + "x 20-day average",
                ok ? Status.PASS : Status.FAIL, ok ? c.ptsVolume() : 0,
                round2(x) + "x" + (c.ptsVolume() == 0 ? " (not scored: the base signal already checks volume)" : "")));
        } else {
            checks.add(new Check("VOLUME", "Volume >= " + c.volumeMultiple() + "x 20-day average", Status.NA, 0, "No average"));
        }

        // VWAP
        if (in.vwap() != null) {
            boolean ok = in.price() < in.vwap();
            checks.add(new Check("VWAP", "Price below VWAP", ok ? Status.PASS : Status.FAIL, ok ? c.ptsBelowVwap() : 0,
                "Price " + round2(in.price()) + " vs VWAP " + round2(in.vwap())));
        } else {
            checks.add(new Check("VWAP", "Price below VWAP", Status.NA, 0, "VWAP not available"));
        }

        // Previous day low or opening-range low
        if (in.prevDayLow() != null || in.openingRangeLow() != null) {
            boolean belowPdl = in.prevDayLow() != null && in.price() < in.prevDayLow();
            boolean belowOr = in.openingRangeLow() != null && in.price() < in.openingRangeLow();
            boolean ok = belowPdl || belowOr;
            String d = (in.prevDayLow() != null ? "Prev-day low " + round2(in.prevDayLow()) : "Prev-day low n/a")
                + (in.openingRangeLow() != null ? ", opening-range low " + round2(in.openingRangeLow()) : ", opening range n/a");
            checks.add(new Check("BELOW_LOW", "Below previous-day low or opening-range low", ok ? Status.PASS : Status.FAIL,
                ok ? c.ptsBelowLow() : 0, d));
        } else {
            checks.add(new Check("BELOW_LOW", "Below previous-day low or opening-range low", Status.NA, 0, "No stored lows"));
        }

        // EMA
        if (in.ema() != null) {
            boolean ok = in.price() < in.ema();
            checks.add(new Check("EMA", "Daily close below " + c.emaPeriod() + " EMA", ok ? Status.PASS : Status.FAIL,
                ok ? c.ptsBelowEma() : 0, "EMA " + round2(in.ema())));
        } else {
            checks.add(new Check("EMA", "Daily close below " + c.emaPeriod() + " EMA", Status.NA, 0, "Not enough daily history"));
        }

        // Index
        if (in.niftyChgPct() != null || in.sectorChgPct() != null) {
            boolean nifty = in.niftyChgPct() != null && in.niftyChgPct() < 0;
            boolean sector = in.sectorChgPct() != null && in.sectorChgPct() < 0;
            boolean ok = nifty || sector;
            String d = "NIFTY " + (in.niftyChgPct() == null ? "n/a" : signed(in.niftyChgPct()) + "%")
                + ", " + (in.sectorIndex() == null ? "sector index n/a"
                          : in.sectorIndex() + " " + (in.sectorChgPct() == null ? "n/a" : signed(in.sectorChgPct()) + "%"));
            checks.add(new Check("INDEX", "NIFTY or sector index falling", ok ? Status.PASS : Status.FAIL,
                ok ? c.ptsIndexFalling() : 0, d));
        } else {
            checks.add(new Check("INDEX", "NIFTY or sector index falling", Status.NA, 0, "No index price today"));
        }

        // Option chain
        if (in.callOiChange() != null && in.putOiChange() != null) {
            boolean ok = in.callOiChange() > 0 && in.putOiChange() < 0;
            checks.add(new Check("OPTION_OI", "Call OI rising, put OI falling (ATM and next 2 strikes)",
                ok ? Status.PASS : Status.FAIL, ok ? c.ptsOptionChain() : 0,
                "Call OI " + signedWhole(in.callOiChange()) + ", put OI " + signedWhole(in.putOiChange())));
        } else {
            checks.add(new Check("OPTION_OI", "Call OI rising, put OI falling (ATM and next 2 strikes)", Status.NA, 0,
                "Option chain or its previous OI not available"));
        }

        // Next candle
        if (in.nextCandleValid() != null) {
            boolean ok = in.nextCandleValid();
            checks.add(new Check("NEXT_CANDLE", "Still valid at the next " + c.candleMinutes() + "-min candle close",
                ok ? Status.PASS : Status.FAIL, ok ? c.ptsNextCandle() : 0,
                in.firstSeen() == null ? "" : "First seen " + in.firstSeen()));
        } else {
            checks.add(new Check("NEXT_CANDLE", "Still valid at the next " + c.candleMinutes() + "-min candle close",
                Status.NA, 0, in.firstSeen() == null ? "First-seen time unknown" : "First seen " + in.firstSeen() + "; candle not closed yet"));
        }

        // Timing penalty
        if (in.firstSeen() != null) {
            boolean early = in.firstSeen().isBefore(LocalTime.of(9, 15).plusMinutes(c.openingMinutes()));
            boolean late = !in.firstSeen().isBefore(LocalTime.of(15, 30).minusMinutes(c.closingMinutes()));
            boolean bad = early || late;
            checks.add(new Check("TIMING", "Not in the first " + c.openingMinutes() + " or last " + c.closingMinutes() + " minutes",
                bad ? Status.FAIL : Status.PASS, bad ? c.penaltyTiming() : 0,
                "Signal first seen " + in.firstSeen() + (early ? " (opening)" : late ? " (closing)" : "")));
        } else {
            checks.add(new Check("TIMING", "Not in the first " + c.openingMinutes() + " or last " + c.closingMinutes() + " minutes",
                Status.NA, 0, "First-seen time unknown"));
        }

        // Event penalty
        if (in.eventDay() != null) {
            boolean ev = in.eventDay();
            checks.add(new Check("EVENT", "No results or event today", ev ? Status.FAIL : Status.PASS, ev ? c.penaltyEvent() : 0,
                ev ? (in.eventNote() == null ? "Event today" : in.eventNote()) : "None in the Events Calendar"));
        } else {
            checks.add(new Check("EVENT", "No results or event today", Status.NA, 0, "Events Calendar unavailable"));
        }

        for (Check ch : checks) total += ch.points();
        int score = Math.max(0, Math.min(100, total));
        return new ScoreResult(score, label(score, c), checks);
    }

    public static String label(int score, Config c) {
        return score >= c.strongMin() ? "Strong" : score >= c.moderateMin() ? "Moderate" : "Weak";
    }

    /** EMA of {@code closesOldestFirst}, seeded with the simple average of the first {@code period}. */
    public static Double ema(List<Double> closesOldestFirst, int period) {
        if (closesOldestFirst == null || period <= 0 || closesOldestFirst.size() < period) return null;
        double sum = 0;
        for (int i = 0; i < period; i++) sum += closesOldestFirst.get(i);
        double e = sum / period, k = 2.0 / (period + 1);
        for (int i = period; i < closesOldestFirst.size(); i++) e = closesOldestFirst.get(i) * k + e * (1 - k);
        return e;
    }

    /**
     * Whether a signal first seen at {@code firstSeen} has lived through the close of the candle it
     * appeared in. Candles are {@code minutes} wide from 09:15. Null while that candle is still open.
     * Only asked of a signal that still qualifies now.
     */
    public static Boolean nextCandleValid(LocalTime firstSeen, LocalTime now, int minutes) {
        if (firstSeen == null || now == null || minutes <= 0) return null;
        long sinceOpen = Math.max(0, java.time.Duration.between(LocalTime.of(9, 15), firstSeen).toMinutes());
        LocalTime close = LocalTime.of(9, 15).plusMinutes((sinceOpen / minutes + 1) * minutes);
        return now.isBefore(close) ? null : Boolean.TRUE;
    }

    /**
     * Call and put OI change over the ATM strike and the next two: calls at ATM and the two above,
     * puts at ATM and the two below. Null when any of those legs has no previous OI.
     */
    public static Double[] optionOiChange(List<OptionLeg> legs, double spot) {
        if (legs == null || legs.isEmpty() || spot <= 0) return new Double[]{null, null};
        TreeSet<Double> strikes = new TreeSet<>();
        for (OptionLeg l : legs) strikes.add(l.strike());
        Double atm = null;
        for (Double s : strikes) if (atm == null || Math.abs(s - spot) < Math.abs(atm - spot)) atm = s;
        if (atm == null) return new Double[]{null, null};
        List<Double> up = new ArrayList<>(), down = new ArrayList<>();
        up.add(atm);
        down.add(atm);
        for (Double s : strikes.tailSet(atm, false)) { if (up.size() >= 3) break; up.add(s); }
        for (Double s : strikes.headSet(atm, false).descendingSet()) { if (down.size() >= 3) break; down.add(s); }
        Double call = sumOiChange(legs, "CE", up), put = sumOiChange(legs, "PE", down);
        return new Double[]{call, put};
    }

    private static Double sumOiChange(List<OptionLeg> legs, String type, Collection<Double> strikes) {
        double sum = 0;
        int found = 0;
        for (OptionLeg l : legs) {
            if (!type.equals(l.optionType()) || !strikes.contains(l.strike())) continue;
            if (l.openInterest() == null || l.previousOi() == null) return null;
            sum += l.openInterest() - l.previousOi();
            found++;
        }
        return found == strikes.size() ? sum : null;
    }

    /** Percentile (0-100) of {@code value} in {@code history}; null with fewer than {@code minHistory} points. */
    public static Double percentile(Double value, List<Double> history, int minHistory) {
        if (value == null || history == null || history.size() < minHistory) return null;
        long below = history.stream().filter(h -> h != null && h < value).count();
        return round2(below * 100.0 / history.size());
    }

    // ── 3. Trade plan and PE suggestion ──────────────────────────────────────

    /** A short on the underlying: entry, stop (swing high or VWAP, the nearer above price), target at rrMin. */
    public record TradePlan(double entry, Double stopLoss, Double target, String stopBasis, Double risk) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("entry", round2(entry));
            m.put("stop_loss", stopLoss == null ? null : round2(stopLoss));
            m.put("target", target == null ? null : round2(target));
            m.put("stop_basis", stopBasis);
            m.put("risk", risk == null ? null : round2(risk));
            return m;
        }
    }

    public static TradePlan plan(double price, Double vwap, Double swingHigh, double rrMin) {
        Double stop = null;
        String basis = null;
        if (vwap != null && vwap > price) { stop = vwap; basis = "VWAP"; }
        if (swingHigh != null && swingHigh > price && (stop == null || swingHigh < stop)) { stop = swingHigh; basis = "Swing high"; }
        if (stop == null) return new TradePlan(price, null, null, "No level above the price", null);
        double risk = stop - price;
        return new TradePlan(price, stop, price - rrMin * risk, basis, risk);
    }

    public record StrikePick(double strike, String expiry, Double ltp, Double delta, Double iv, Double ivPercentile,
                             Double oi, Double oiChange, Double volume, Double spreadPct, int score,
                             List<String> reasons, Double entry, Double stopLoss, Double target) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("strike", strike);
            m.put("expiry", expiry);
            m.put("ltp", ltp);
            m.put("delta", delta);
            m.put("iv", iv);
            m.put("iv_percentile", ivPercentile);
            m.put("oi", oi);
            m.put("oi_change", oiChange);
            m.put("volume", volume);
            m.put("spread_pct", spreadPct);
            m.put("score", score);
            m.put("reasons", reasons);
            m.put("entry", entry);
            m.put("stop_loss", stopLoss);
            m.put("target", target);
            return m;
        }
    }

    /** True when the chosen expiry is too close and the next one should be used. */
    public static boolean useNextExpiry(int tradingDaysLeft, Config c) {
        return tradingDaysLeft < c.minDaysToExpiry();
    }

    /**
     * Scores the put strikes within five strikes of the money and returns the best {@code max}
     * with a positive score. Premium stop and target follow the underlying's plan through delta;
     * without delta they are left empty rather than guessed.
     */
    public static List<StrikePick> pickPuts(List<OptionLeg> legs, double spot, String expiry, Double ivPercentile,
                                            int lotSize, TradePlan plan, Config c, int max) {
        List<StrikePick> out = new ArrayList<>();
        if (legs == null || spot <= 0) return out;
        List<OptionLeg> puts = legs.stream().filter(l -> "PE".equals(l.optionType()) && l.ltp() != null && l.ltp() > 0)
            .sorted(Comparator.comparingDouble(OptionLeg::strike)).toList();
        if (puts.isEmpty()) return out;
        int atmIdx = 0;
        for (int i = 1; i < puts.size(); i++)
            if (Math.abs(puts.get(i).strike() - spot) < Math.abs(puts.get(atmIdx).strike() - spot)) atmIdx = i;
        int lot = Math.max(1, lotSize);
        for (int i = Math.max(0, atmIdx - 5); i <= Math.min(puts.size() - 1, atmIdx + 5); i++) {
            OptionLeg l = puts.get(i);
            int s = 0;
            List<String> why = new ArrayList<>();
            Double d = l.delta() == null ? null : Math.abs(l.delta());
            if (d != null) {
                if (d >= c.deltaMin() && d <= c.deltaMax()) { s += 30; why.add("Delta " + round2(-d) + " in the preferred band"); }
                else if (d < 0.25) { s -= 30; why.add("Deep OTM (delta " + round2(-d) + ")"); }
                else if (d >= c.deltaMin() - 0.10 && d <= c.deltaMax() + 0.10) { s += 10; why.add("Delta " + round2(-d) + " near the band"); }
                else { s -= 10; why.add("Delta " + round2(-d) + " outside the band"); }
            } else {
                int off = i - atmIdx;               // positive = higher strike = in the money for a put
                if (off == 0 || off == 1) { s += 20; why.add(off == 0 ? "ATM (no delta from the broker)" : "1 strike ITM (no delta from the broker)"); }
                else if (off <= -3) { s -= 30; why.add("Deep OTM"); }
                else if (off < 0) { s -= 5; why.add("OTM"); }
            }
            if (ivPercentile != null) {
                if (ivPercentile < c.ivPctMax()) { s += 10; why.add("IV percentile " + ivPercentile + " < " + c.ivPctMax()); }
                else { s -= 10; why.add("IV percentile " + ivPercentile + " is high"); }
            }
            Double spread = null;
            if (l.bid() != null && l.ask() != null && l.ask() >= l.bid()) {
                spread = round2((l.ask() - l.bid()) / l.ltp() * 100.0);
                if (spread < c.maxSpreadPct()) { s += 10; why.add("Spread " + spread + "% of premium"); }
                else { s -= spread > 3 * c.maxSpreadPct() ? 20 : 10; why.add("Wide spread " + spread + "%"); }
            }
            boolean liquid = l.openInterest() != null && l.volume() != null
                && l.openInterest() >= c.minOiLots() * lot && l.volume() >= c.minVolumeLots() * lot;
            if (l.openInterest() != null && l.volume() != null) {
                if (liquid) { s += 10; why.add("Liquid (OI and volume above the minimum)"); }
                else { s -= 20; why.add("Thin: OI or volume below the minimum"); }
            }
            if (l.theta() != null) {
                double tp = Math.abs(l.theta()) / l.ltp() * 100.0;
                if (tp > c.maxThetaPct()) { s -= 10; why.add("High theta: " + round2(tp) + "% of premium a day"); }
            }
            Double entry = l.ltp(), sl = null, tgt = null;
            if (d != null && plan != null && plan.stopLoss() != null && plan.target() != null) {
                sl = round2(Math.max(0.05, l.ltp() - d * (plan.stopLoss() - spot)));
                tgt = round2(l.ltp() + d * (spot - plan.target()));
            }
            Double oiChg = l.openInterest() != null && l.previousOi() != null ? l.openInterest() - l.previousOi() : null;
            out.add(new StrikePick(l.strike(), expiry, l.ltp(), l.delta(), l.iv(), ivPercentile, l.openInterest(), oiChg,
                l.volume(), spread, s, why, entry, sl, tgt));
        }
        return out.stream().filter(p -> p.score() > 0)
            .sorted(Comparator.comparingInt(StrikePick::score).reversed()
                .thenComparingDouble(p -> p.delta() == null ? 1 : Math.abs(Math.abs(p.delta()) - (c.deltaMin() + c.deltaMax()) / 2)))
            .limit(max).toList();
    }

    // ── 4. Outcome and stats ─────────────────────────────────────────────────

    public record DayBar(LocalDate date, double high, double low, double close) {}

    /** TARGET_HIT, SL_HIT or TIME_EXIT; OPEN while undecided. R is the move in units of the stop distance. */
    public record Outcome(String result, LocalDate date, Double exitPrice, Double r) {}

    /**
     * A short from {@code entry}, judged on the daily bars AFTER the signal day. A bar that touches
     * both levels counts as the stop (the bar cannot say which came first). After {@code maxDays}
     * bars, a time exit at that bar's close.
     */
    public static Outcome outcome(double entry, Double stop, Double target, List<DayBar> after, int maxDays) {
        if (stop == null || target == null || stop <= entry) return new Outcome("NO_PLAN", null, null, null);
        double risk = stop - entry;
        int n = 0;
        for (DayBar b : after) {
            n++;
            if (b.high() >= stop) return new Outcome("SL_HIT", b.date(), stop, -1.0);
            if (b.low() <= target) return new Outcome("TARGET_HIT", b.date(), target, round2((entry - target) / risk));
            if (n >= maxDays) return new Outcome("TIME_EXIT", b.date(), b.close(), round2((entry - b.close()) / risk));
        }
        return new Outcome("OPEN", null, null, null);
    }

    /** One signal as the stats see it. {@code checks} maps a check key to PASS/FAIL/NA. */
    public record Tracked(String buildup, Integer score, String label, Map<String, String> checks, String result, Double r) {}

    /**
     * Win rate and expectancy (average R) for: every signal (the existing logic alone), each score
     * band, each buildup and each check passed. Only decided outcomes count; open ones are listed.
     */
    public static List<Map<String, Object>> stats(List<Tracked> rows) {
        List<Map<String, Object>> out = new ArrayList<>();
        out.add(group("Every signal (all four conditions)", "ALL", rows));
        for (String lbl : List.of("Strong", "Moderate", "Weak"))
            out.add(group("Score: " + lbl, "LABEL_" + lbl.toUpperCase(), rows.stream().filter(r -> lbl.equals(r.label())).toList()));
        for (Buildup b : Buildup.values())
            out.add(group("Buildup: " + b.label, "BUILDUP_" + b.name(), rows.stream().filter(r -> b.name().equals(r.buildup())).toList()));
        for (String k : CHECK_KEYS)
            out.add(group("Check passed: " + k, "PASS_" + k,
                rows.stream().filter(r -> r.checks() != null && "PASS".equals(r.checks().get(k))).toList()));
        return out;
    }

    static Map<String, Object> group(String name, String key, List<Tracked> rows) {
        List<Tracked> closed = rows.stream().filter(r -> r.r() != null).toList();
        long wins = closed.stream().filter(r -> r.r() > 0).count();
        double sumR = closed.stream().mapToDouble(Tracked::r).sum();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("group", name);
        m.put("key", key);
        m.put("signals", rows.size());
        m.put("decided", closed.size());
        m.put("open", rows.size() - closed.size());
        m.put("target_hit", closed.stream().filter(r -> "TARGET_HIT".equals(r.result())).count());
        m.put("sl_hit", closed.stream().filter(r -> "SL_HIT".equals(r.result())).count());
        m.put("time_exit", closed.stream().filter(r -> "TIME_EXIT".equals(r.result())).count());
        m.put("win_rate", closed.isEmpty() ? null : round2(wins * 100.0 / closed.size()));
        m.put("expectancy_r", closed.isEmpty() ? null : round2(sumR / closed.size()));
        return m;
    }

    // ── Strict mode ──────────────────────────────────────────────────────────

    /**
     * Hides signals that fail the chosen secondary filters - ONLY when {@code strict} is true.
     * With Strict mode off the same list comes back, the same objects in the same order.
     *
     * <p>Filters: a check key (it must PASS; NA fails, as Strict means "confirmed"),
     * BUILDUP_BEARISH (short buildup or long unwinding), BUILDUP_SHORT, NO_SHORT_COVERING.
     * {@code minScore} hides lower scores.
     */
    public static List<Map<String, Object>> strictFilter(List<Map<String, Object>> rows, boolean strict,
                                                         Set<String> filters, Integer minScore) {
        if (!strict || rows == null) return rows;
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) if (passes(r, filters, minScore)) out.add(r);
        return out;
    }

    @SuppressWarnings("unchecked")
    static boolean passes(Map<String, Object> r, Set<String> filters, Integer minScore) {
        if (minScore != null) {
            Object s = r.get("score");
            if (!(s instanceof Number n) || n.intValue() < minScore) return false;
        }
        if (filters == null) return true;
        String b = String.valueOf(r.get("buildup"));
        Map<String, String> status = new LinkedHashMap<>();
        Object checks = r.get("checks");
        if (checks instanceof List<?> list)
            for (Object o : list) if (o instanceof Map<?, ?> m) status.put(String.valueOf(m.get("key")), String.valueOf(m.get("status")));
        for (String f : filters) {
            switch (f) {
                case "BUILDUP_BEARISH" -> { if (!"SHORT_BUILDUP".equals(b) && !"LONG_UNWINDING".equals(b)) return false; }
                case "BUILDUP_SHORT" -> { if (!"SHORT_BUILDUP".equals(b)) return false; }
                case "NO_SHORT_COVERING" -> { if ("SHORT_COVERING".equals(b)) return false; }
                default -> { if (CHECK_KEYS.contains(f) && !"PASS".equals(status.get(f))) return false; }
            }
        }
        return true;
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    public static double round2(double v) { return Math.round(v * 100.0) / 100.0; }

    private static String signed(double v) { return (v > 0 ? "+" : "") + round2(v); }

    private static String signedWhole(double v) { return (v > 0 ? "+" : "") + Math.round(v); }
}
