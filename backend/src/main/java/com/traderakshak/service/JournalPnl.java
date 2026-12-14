package com.traderakshak.service;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The one P&amp;L formula for the Trade Journal: the trade list, the open positions, the equity
 * curve's history and its live point all call this, so no two of them can disagree about what a
 * position made.
 *
 * <pre>
 *   Long:  (exit or mark - entry) x quantity - charges
 *   Short: (entry - exit or mark) x quantity - charges
 *   quantity = lots x lot size
 * </pre>
 *
 * <p>An F&amp;O position still open after its expiry settles at the expiry-day close: a future at
 * its own close (the underlying's when the contract's is not stored), an option at its intrinsic
 * value from the underlying's close - so an out-of-the-money option settles at 0.
 *
 * <p>Pure on purpose: no database, no prices, no clock. Callers pass those in, which is what lets
 * the unit tests pin every case.
 */
public final class JournalPnl {

    private JournalPnl() {}

    /** The market closes at 15:30; a contract expiring today has not expired before that. */
    public static final LocalTime MARKET_CLOSE = LocalTime.of(15, 30);

    public enum Side {
        LONG, SHORT;
        public static Side of(String s) {
            return s != null && s.trim().toUpperCase(Locale.ROOT).startsWith("S") ? SHORT : LONG;
        }
    }

    /** P&amp;L at a price: the exit price for a closed trade, the mark for an open one. */
    public static double pnl(Side side, double entry, double price, double quantity, double charges) {
        return round(gross(side, entry, price, quantity) - charges);
    }

    /** Before charges. */
    public static double gross(Side side, double entry, double price, double quantity) {
        double move = side == Side.SHORT ? entry - price : price - entry;
        return round(move * quantity);
    }

    /** lots x lot size; an equity trade is lots = quantity with a lot size of 1. */
    public static int quantity(int lots, int lotSize) {
        return Math.max(0, lots) * Math.max(1, lotSize);
    }

    /**
     * True once the contract has expired: the day after expiry, or expiry day after the close.
     * An equity trade (no expiry) never expires.
     */
    public static boolean expired(LocalDate expiry, LocalDate today, LocalTime now) {
        if (expiry == null) return false;
        if (today.isAfter(expiry)) return true;
        return today.equals(expiry) && !now.isBefore(MARKET_CLOSE);
    }

    /**
     * The price an expired position settles at, or null when the close it needs is not known.
     *
     * @param instrumentType FUT, CE or PE
     * @param underlyingClose the underlying's close on expiry day
     * @param contractClose   the contract's own close on expiry day (futures only)
     */
    public static Double settlement(String instrumentType, Double strike,
                                    Double underlyingClose, Double contractClose) {
        String t = instrumentType == null ? "" : instrumentType.trim().toUpperCase(Locale.ROOT);
        switch (t) {
            case "FUT":
                if (contractClose != null && contractClose > 0) return contractClose;
                return underlyingClose != null && underlyingClose > 0 ? underlyingClose : null;
            case "CE":
                if (underlyingClose == null || underlyingClose <= 0 || strike == null) return null;
                return round(Math.max(0, underlyingClose - strike));
            case "PE":
                if (underlyingClose == null || underlyingClose <= 0 || strike == null) return null;
                return round(Math.max(0, strike - underlyingClose));
            default:
                return null;
        }
    }

    /** "NIFTY 26DEC 24000 CE", "BANKNIFTY 26DEC FUT", or the symbol for an equity trade. */
    public static String label(String underlying, String instrumentType, LocalDate expiry, Double strike) {
        String u = underlying == null ? "" : underlying.trim().toUpperCase(Locale.ROOT);
        String t = instrumentType == null ? "EQ" : instrumentType.trim().toUpperCase(Locale.ROOT);
        if ("EQ".equals(t) || t.isBlank() || expiry == null) return u;
        String exp = String.format("%02d%s", expiry.getDayOfMonth(),
            expiry.getMonth().name().substring(0, 3));
        if ("FUT".equals(t)) return u + " " + exp + " FUT";
        return u + " " + exp + " " + strikeText(strike) + " " + t;
    }

    static String strikeText(Double strike) {
        if (strike == null) return "";
        return strike == Math.rint(strike) ? String.valueOf(strike.longValue())
            : String.valueOf(round(strike));
    }

    // ── The equity curve's daily value, used by the history and the live point alike ─────────

    /** A trade as the curve sees it. exitDate null = still open. */
    public record CurveTrade(long id, String type, String segment, Side side,
                             LocalDate entryDate, LocalDate exitDate, double entryPrice,
                             Double exitPrice, int quantity, double charges, boolean chargesTyped,
                             String priceKey, LocalDate expiry, String product) {}

    /** Close (or live mark) of an instrument on a day; null when none is known. */
    @FunctionalInterface
    public interface PriceLookup { Double price(String priceKey, LocalDate day); }

    /** The exit charge still to pay if an open trade were closed at this price. */
    @FunctionalInterface
    public interface ExitCharge { double at(CurveTrade t, double price); }

    /** One account x segment's figures on one day. openPl and total are null for a gap. */
    public record Bucket(String type, String segment, double realised, Double openPl,
                         int openTrades, int unpriced) {
        public Double total() { return openPl == null ? null : round(realised + openPl); }
    }

    /** P&amp;L of an open trade marked at a price, net of what it has paid and will pay. */
    public static double openPnl(CurveTrade t, double mark, ExitCharge exit) {
        double charges = t.charges() + (t.chargesTyped() || exit == null ? 0 : exit.at(t, mark));
        return pnl(t.side(), t.entryPrice(), mark, t.quantity(), charges);
    }

    /** P&amp;L of a closed trade. */
    public static double closedPnl(CurveTrade t) {
        return pnl(t.side(), t.entryPrice(), t.exitPrice() == null ? 0 : t.exitPrice(),
                   t.quantity(), t.charges());
    }

    /**
     * Every account x segment's figures at the close of one day.
     *
     * <p>Realised counts each trade closed on or before the day. An open trade (entered on or
     * before the day, not yet exited) is marked at the day's price; a missing price makes that
     * bucket's open P&amp;L null - a gap, not a guess. An F&amp;O trade past its expiry with no
     * settlement recorded is counted as unpriced and left out rather than valued.
     */
    public static Map<String, Bucket> dayValue(Collection<CurveTrade> trades, LocalDate day,
                                               PriceLookup prices, ExitCharge exit) {
        Map<String, double[]> acc = new LinkedHashMap<>();   // realised, open, openTrades, unpriced, gap
        Map<String, String[]> keys = new LinkedHashMap<>();
        for (CurveTrade t : trades) {
            if (t.entryDate() == null || t.entryDate().isAfter(day)) continue;
            String k = t.type() + "|" + t.segment();
            keys.putIfAbsent(k, new String[]{t.type(), t.segment()});
            double[] a = acc.computeIfAbsent(k, x -> new double[5]);
            boolean closedByDay = t.exitDate() != null && !t.exitDate().isAfter(day);
            if (closedByDay) {
                a[0] += closedPnl(t);
                continue;
            }
            if (t.expiry() != null && day.isAfter(t.expiry())) {   // expired, settlement unknown
                a[3]++;
                continue;
            }
            a[2]++;
            Double mark = prices == null ? null : prices.price(t.priceKey(), day);
            if (mark == null || mark <= 0) { a[4] = 1; a[3]++; continue; }
            a[1] += openPnl(t, mark, exit);
        }
        Map<String, Bucket> out = new LinkedHashMap<>();
        for (var e : acc.entrySet()) {
            double[] a = e.getValue();
            String[] k = keys.get(e.getKey());
            out.put(e.getKey(), new Bucket(k[0], k[1], round(a[0]),
                a[4] > 0 ? null : round(a[1]), (int) a[2], (int) a[3]));
        }
        return out;
    }

    // ── The equity curve itself: one function over the stored daily snapshots ───────────────

    /** A stored snapshot row. */
    public record Snapshot(LocalDate date, String type, String segment, double realised,
                           Double openPl, Double total, int openTrades, int unpriced, String source) {}

    /** One point of the curve; value null = a gap. {@code bySegment} is keyed by {@link #CATEGORIES}. */
    public record Point(LocalDate date, Double value, Map<String, Double> bySegment,
                        Double realised, Double total, int openTrades) {}

    public static final List<String> SEGMENTS = List.of("EQUITY", "FUTURES", "OPTIONS");
    public static final List<String> TYPES = List.of("MANUAL", "PAPER");
    /** The chart's filter and its breakdown. Each trade is in exactly one, so the four add up to All. */
    public static final List<String> CATEGORIES = List.of("EQUITY", "FUTURES", "OPTIONS", "PAPER");

    /** Simulated money is Paper whatever was traded; real money goes by its segment. */
    public static String category(String type, String segment) { return "PAPER".equals(type) ? "PAPER" : segment; }

    /**
     * The curve for a set of accounts, segments and a metric over a range.
     *
     * @param metric OPEN, REALISED or TOTAL
     * @param range  1M, 3M, 6M, 1Y or ALL, counted back from the latest day stored
     */
    public static List<Point> curve(Collection<Snapshot> rows, Collection<String> types,
                                    Collection<String> segments, String metric, String range) {
        Map<LocalDate, List<Snapshot>> byDay = new java.util.TreeMap<>();
        for (Snapshot s : rows) {
            if (!types.contains(s.type()) || !segments.contains(s.segment())) continue;
            byDay.computeIfAbsent(s.date(), d -> new ArrayList<>()).add(s);
        }
        if (byDay.isEmpty()) return List.of();
        LocalDate last = ((java.util.TreeMap<LocalDate, List<Snapshot>>) byDay).lastKey();
        LocalDate from = rangeStart(last, range);
        String m = metric == null ? "TOTAL" : metric.toUpperCase(Locale.ROOT);
        List<Point> out = new ArrayList<>();
        for (var e : byDay.entrySet()) {
            if (from != null && e.getKey().isBefore(from)) continue;
            Map<String, Double> seg = new LinkedHashMap<>();
            java.util.Set<String> segGap = new java.util.HashSet<>();
            double sum = 0, realised = 0, total = 0;
            boolean totalGap = false;
            int open = 0;
            for (Snapshot s : e.getValue()) {
                Double v = valueOf(s, m);
                String cat = category(s.type(), s.segment());
                if (v == null) segGap.add(cat);
                else { seg.merge(cat, v, Double::sum); sum += v; }
                realised += s.realised();
                if (s.total() == null) totalGap = true; else total += s.total();
                open += s.openTrades();
            }
            seg.replaceAll((k, v) -> v == null ? null : round(v));
            for (String g : segGap) seg.put(g, null);
            out.add(new Point(e.getKey(), segGap.isEmpty() ? round(sum) : null, seg, round(realised),
                totalGap ? null : round(total), open));
        }
        return out;
    }

    /** A snapshot's figure for a metric: OPEN, REALISED or TOTAL. */
    public static Double valueOf(Snapshot s, String metric) {
        String m = metric == null ? "TOTAL" : metric.toUpperCase(Locale.ROOT);
        return switch (m) {
            case "OPEN" -> s.openPl();
            case "REALISED", "REALIZED" -> s.realised();
            default -> s.total();
        };
    }

    /** First day of a range ending on {@code last}; null for ALL. */
    public static LocalDate rangeStart(LocalDate last, String range) {
        String r = range == null ? "ALL" : range.toUpperCase(Locale.ROOT);
        return switch (r) {
            case "1M" -> last.minusMonths(1);
            case "3M" -> last.minusMonths(3);
            case "6M" -> last.minusMonths(6);
            case "1Y" -> last.minusYears(1);
            default -> null;
        };
    }

    static double round(double v) { return Math.round(v * 100.0) / 100.0; }
}
