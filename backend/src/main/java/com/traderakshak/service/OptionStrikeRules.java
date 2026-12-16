package com.traderakshak.service;

import com.traderakshak.broker.BrokerModels.ContractBar;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Option Strike Price: one contract's daily bars turned into activity rows. Pure functions; nothing
 * here reads a broker or the database.
 *
 * <p><b>Days without a trade.</b> Open interest only changes when a contract trades, so on a day
 * without one the previous figure still stands and the change is zero. Such a day has no price of its
 * own; "previous price" is always the last traded close, as NSE publishes it.
 */
final class OptionStrikeRules {

    private OptionStrikeRules() {}

    static final int AVG_SESSIONS = 20;
    static final LocalTime CLOSE = LocalTime.of(15, 30);

    enum BuildUp {
        LONG_BUILDUP("Long Build-up"), SHORT_BUILDUP("Short Build-up / Writing"), SHORT_COVERING("Short Covering"),
        LONG_UNWINDING("Long Unwinding"), NO_CHANGE("No clear change"), FIRST_TRADE("First traded day"),
        NO_TRADE("No trade"), UNKNOWN("Not available");

        final String label;
        BuildUp(String label) { this.label = label; }
    }

    record Contract(String type, double strike) {
        boolean call() { return "CE".equals(type); }
    }

    /** The share, and the future of the same expiry when it traded, and the time both are from. */
    record Market(double spot, Double future, LocalDateTime at) {}

    /**
     * The running day, whose bar comes from the option chain.
     *
     * @param prevOi    the chain's own previous-day OI, or null
     * @param gapBefore the session before it is not in the history yet, so the last price there is an older one
     */
    record Live(LocalDate date, Double prevOi, boolean gapBefore) {}

    /** One contract on one day. Anything that could not be known is null. Volume and OI are in shares. */
    record Day(LocalDate date, Contract contract, boolean live, Double underlying, Double prevOi, Double oi, Double oiChange,
               Double oiChangePct, Double prevPrice, Double price, Double pricePct, double volume, Double avgVolume,
               int avgSessions, double turnover, OptionMath.Greeks greeks, BuildUp buildUp) {}

    /** One contract over the chosen dates. */
    record Period(Contract contract, Double startOi, Double endOi, Double oiChange, Double oiChangePct,
                  Double startPrice, Double endPrice, Double pricePct, double volume, double turnover,
                  Double peakOi, LocalDate peakDate, int risingDays, int fallingDays, BuildUp buildUp) {}

    static BuildUp classify(Double priceBefore, Double price, Double oiBefore, Double oi) {
        if (priceBefore == null || price == null || oiBefore == null || oi == null) return BuildUp.UNKNOWN;
        int p = Double.compare(price, priceBefore), o = Double.compare(oi, oiBefore);
        if (p == 0 || o == 0) return BuildUp.NO_CHANGE;
        if (o > 0) return p > 0 ? BuildUp.LONG_BUILDUP : BuildUp.SHORT_BUILDUP;
        return p > 0 ? BuildUp.SHORT_COVERING : BuildUp.LONG_UNWINDING;
    }

    /**
     * Every day of one contract from its first trade on. The bars must start at its listing, so that
     * nothing came before the first one: its OI then started from zero.
     *
     * @param sessions the market's trading days, oldest first
     * @param live     null when no bar is from the running chain
     */
    static List<Day> days(Contract c, List<ContractBar> bars, Collection<LocalDate> sessions, Map<LocalDate, Market> market,
                          LocalDate expiry, double rate, Live live) {
        Map<LocalDate, ContractBar> byDate = new TreeMap<>();
        boolean anyOi = false;
        for (ContractBar b : bars) {
            byDate.put(b.date(), b);
            anyOi |= b.openInterest() != null && b.openInterest() > 0;
        }
        List<Day> out = new ArrayList<>();
        List<Double> volumes = new ArrayList<>();
        Double lastOi = 0.0, lastPrice = null;
        boolean started = false;
        for (LocalDate d : sessions) {
            if (d.isAfter(expiry)) break;
            ContractBar b = byDate.get(d);
            boolean now = live != null && d.equals(live.date());
            boolean traded = b != null && b.volume() > 0 && b.close() > 0;
            // Zero on every day is a broker that does not send OI, not a contract nobody holds.
            Double sent = b == null || !anyOi ? null : b.openInterest();
            if (!started && !traded && (sent == null || sent <= 0)) continue;
            boolean gap = now && live.gapBefore();
            if (now && live.prevOi() != null) lastOi = live.prevOi();
            else if (gap) lastOi = null;
            Double before = gap ? null : lastPrice;
            Double oi = sent != null ? sent : traded ? null : lastOi;
            Double change = oi == null || lastOi == null ? null : oi - lastOi;
            Double price = traded ? b.close() : null;
            int n = Math.min(AVG_SESSIONS, volumes.size());
            Double avg = n == 0 ? null
                : volumes.subList(volumes.size() - n, volumes.size()).stream().mapToDouble(x -> x).average().orElse(0);
            Market m = market.get(d);
            // With a session missing in between, nothing held before this day still makes it the first position.
            boolean first = !started && (!gap || lastOi != null && lastOi == 0);
            BuildUp up = !traded ? BuildUp.NO_TRADE : first ? BuildUp.FIRST_TRADE : classify(before, price, lastOi, oi);
            // The broker sends no traded value: the volume at the day's typical price is the estimate.
            double typical = !traded ? 0 : b.high() > 0 && b.low() > 0 ? (b.high() + b.low() + b.close()) / 3 : b.close();
            out.add(new Day(d, c, now, m == null ? null : m.spot(), lastOi, oi, change, pct(change, lastOi), before, price,
                price == null || before == null ? null : (price - before) / before * 100, traded ? b.volume() : 0, avg, n,
                traded ? b.volume() * typical : 0, traded && m != null ? greeks(c, price, m, expiry, rate) : null, up));
            started = true;
            volumes.add(traded ? b.volume() : 0);
            lastOi = oi;
            if (price != null) lastPrice = price;
        }
        return out;
    }

    private static OptionMath.Greeks greeks(Contract c, double price, Market m, LocalDate expiry, double rate) {
        double years = Duration.between(m.at(), expiry.atTime(CLOSE)).toMinutes() / (365.0 * 24 * 60);
        if (years <= 0) return null;
        double forward = m.future() != null ? m.future() : m.spot() * Math.exp(rate * years);
        return OptionMath.of(c.call(), price, m.spot(), forward, c.strike(), years, rate);
    }

    /** The chosen days of one contract as one line; null when there are none. One contract, oldest first. */
    static Period period(List<Day> days) {
        if (days.isEmpty()) return null;
        Day first = days.get(0), last = days.get(days.size() - 1);
        Double peak = null, startPrice = first.prevPrice(), endPrice = last.price() != null ? last.price() : last.prevPrice();
        LocalDate peakDate = null;
        double volume = 0, turnover = 0;
        int rising = 0, falling = 0;
        for (Day d : days) {
            if (d.oi() != null && (peak == null || d.oi() > peak)) { peak = d.oi(); peakDate = d.date(); }
            volume += d.volume();
            turnover += d.turnover();
            if (d.oiChange() != null && d.oiChange() > 0) rising++;
            if (d.oiChange() != null && d.oiChange() < 0) falling++;
        }
        Double change = last.oi() == null || first.prevOi() == null ? null : last.oi() - first.prevOi();
        // First traded inside these dates: no price came before, so its first close stands in for one.
        if (first.buildUp() == BuildUp.FIRST_TRADE) startPrice = first.price();
        BuildUp up = volume == 0 ? BuildUp.NO_TRADE
            : first.buildUp() == BuildUp.FIRST_TRADE && days.size() == 1 ? BuildUp.FIRST_TRADE
            : classify(startPrice, endPrice, first.prevOi(), last.oi());
        return new Period(first.contract(), first.prevOi(), last.oi(), change, pct(change, first.prevOi()), startPrice, endPrice,
            startPrice == null || endPrice == null ? null : (endPrice - startPrice) / startPrice * 100,
            volume, turnover, peak, peakDate, rising, falling, up);
    }

    private static Double pct(Double change, Double before) {
        return change == null || before == null || before <= 0 ? null : change / before * 100;
    }

    /** The filters of the screen and of its downloads. A blank one lets everything through. */
    record Filter(String type, Double strike, Double minOiChange, Double minVolume, Double minOi, Double minTurnover, String buildUp) {

        static Filter of(String type, Double strike) { return new Filter(type, strike, null, null, null, null, null); }

        boolean allows(Contract c) {
            return (type == null || type.isBlank() || "BOTH".equalsIgnoreCase(type) || type.equalsIgnoreCase(c.type()))
                && (strike == null || Math.abs(strike - c.strike()) < 0.005);
        }

        boolean allows(Day d) {
            return allows(d.contract()) && atLeast(minOiChange, d.oiChange()) && atLeast(minVolume, d.volume())
                && atLeast(minOi, d.oi()) && atLeast(minTurnover, d.turnover())
                && (buildUp == null || buildUp.isBlank() || buildUp.equalsIgnoreCase(d.buildUp().name()));
        }

        private static boolean atLeast(Double min, Double v) { return min == null || v != null && v >= min; }
    }
}
