package com.traderakshak.service.scanner;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * One symbol's OHLCV bars, oldest first, in primitive arrays.
 *
 * <p>Weekly and monthly bars are built from the daily ones on the CALENDAR, the way TradingView and
 * Chartink draw them: one bar per Monday-to-Friday week and one per calendar month - open of the
 * first session, high and low over the period, close of the last session, volume summed. A week
 * with a holiday is a 4-session bar, not a slice of five sessions that leaks into the next week.
 * The current, unfinished week or month is kept as the last bar, as both sites show it.
 */
public final class Candles {

    public final LocalDate[] date;
    public final double[] open, high, low, close, volume;

    public Candles(LocalDate[] date, double[] open, double[] high, double[] low, double[] close, double[] volume) {
        this.date = date;
        this.open = open;
        this.high = high;
        this.low = low;
        this.close = close;
        this.volume = volume;
    }

    public int size() { return close.length; }

    public LocalDate lastDate() { return date.length == 0 ? null : date[date.length - 1]; }

    /** The series an indicator reads: open, high, low, close or volume. */
    public double[] source(String name) {
        return switch (name == null ? "close" : name.toLowerCase()) {
            case "open" -> open;
            case "high" -> high;
            case "low" -> low;
            case "volume" -> volume;
            default -> close;
        };
    }

    /** Monday-to-Friday weeks; a bar's date is its last session. */
    public Candles weekly() {
        return group(d -> d.with(DayOfWeek.MONDAY));
    }

    /** Calendar months; a bar's date is its last session. */
    public Candles monthly() {
        return group(YearMonth::from);
    }

    private Candles group(Function<LocalDate, Object> keyOf) {
        int n = size();
        List<int[]> spans = new ArrayList<>();
        int start = 0;
        for (int i = 1; i <= n; i++) {
            if (i == n || !Objects.equals(keyOf.apply(date[i]), keyOf.apply(date[start]))) {
                spans.add(new int[]{start, i});
                start = i;
            }
        }
        int m = spans.size();
        LocalDate[] d = new LocalDate[m];
        double[] o = new double[m], h = new double[m], l = new double[m], c = new double[m], v = new double[m];
        for (int k = 0; k < m; k++) {
            int from = spans.get(k)[0], to = spans.get(k)[1];
            d[k] = date[to - 1];
            o[k] = open[from];
            c[k] = close[to - 1];
            double hi = high[from], lo = low[from], vol = 0;
            for (int i = from; i < to; i++) {
                hi = Math.max(hi, high[i]);
                lo = Math.min(lo, low[i]);
                vol += volume[i];
            }
            h[k] = hi;
            l[k] = lo;
            v[k] = vol;
        }
        return new Candles(d, o, h, l, c, v);
    }
}
