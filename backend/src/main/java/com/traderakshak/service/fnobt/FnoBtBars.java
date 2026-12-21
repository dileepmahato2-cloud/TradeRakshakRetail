package com.traderakshak.service.fnobt;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Candles for one stock on one timeframe, oldest first, read from the one master table.
 *
 * <p>The window loaded is wider than the range being studied, by the timeframe's warm-up count, so
 * the indicator on the first studied bar is as well-founded as the indicator on the last. Loading
 * only the range would quietly make early results worse than late ones, and the difference would
 * look like the strategy behaving differently at the start of the period.
 */
@Service
public class FnoBtBars {

    @PersistenceContext
    private EntityManager em;

    /** One candle. {@code time} is null on a daily bar. */
    public record Bar(LocalDate date, LocalTime time, double open, double high, double low,
                      double close, double volume) {

        /** Where a bar sits in time, for ordering and for holding-period arithmetic. */
        public LocalDateTime at() { return time == null ? date.atStartOfDay() : date.atTime(time); }
    }

    /**
     * Bars up to {@code to}, including {@code warmupBars} before {@code from}. Oldest first.
     *
     * <p>Rows with a non-positive close are dropped: a zero close is a hole in the feed, and
     * feeding it to an RSI produces a move that never happened.
     */
    @SuppressWarnings("unchecked")
    public List<Bar> load(String symbol, String timeframeKey, LocalDate from, LocalDate to, int warmupBars) {
        boolean daily = "DAILY".equalsIgnoreCase(timeframeKey);
        String mode = daily ? "DAILY" : "INTRADAY";
        // Warm-up is counted in bars, and an hourly session holds about seven of them. Asking for
        // calendar days instead would under-fetch on hourly and over-fetch on daily.
        int perSession = daily ? 1 : 7;
        LocalDate start = from.minusDays((long) Math.ceil(warmupBars / (double) perSession) * 2L + 10L);

        List<Object[]> rows = em.createNativeQuery(
            "SELECT trade_date, candle_time, open, high, low, close, "
          + "COALESCE(NULLIF(volume,0), total_volume, 0) "
          + "FROM broker_market_candles "
          + "WHERE UPPER(COALESCE(symbol,'')) = :sym AND UPPER(COALESCE(candle_mode,'')) = :mode "
          + "AND trade_date >= :start AND trade_date <= :to AND COALESCE(close,0) > 0 "
          + "ORDER BY trade_date, candle_time")
            .setParameter("sym", symbol.toUpperCase())
            .setParameter("mode", mode)
            .setParameter("start", start.toString())
            .setParameter("to", to.toString())
            .getResultList();

        List<Bar> out = new ArrayList<>(rows.size());
        for (Object[] r : rows) {
            LocalDate d = FnoBtCoverageService.toDate(r[0]);
            if (d == null) continue;
            out.add(new Bar(d, daily ? null : toTime(r[1]),
                num(r[2]), num(r[3]), num(r[4]), num(r[5]), num(r[6])));
        }
        return out;
    }

    /** Closes of the bars given, which is what the Stochastic RSI reads. */
    public static double[] closes(List<Bar> bars) {
        double[] c = new double[bars.size()];
        for (int i = 0; i < bars.size(); i++) c[i] = bars.get(i).close();
        return c;
    }

    /** Daily bars keyed by date, for the volume screening, which is always day-against-day. */
    @SuppressWarnings("unchecked")
    public List<Bar> dailyBars(String symbol, LocalDate from, LocalDate to, int lookbackSessions) {
        return load(symbol, "DAILY", from, to, Math.max(lookbackSessions + 2, 25));
    }

    static LocalTime toTime(Object v) {
        if (v == null) return null;
        if (v instanceof java.sql.Time t) return t.toLocalTime();
        if (v instanceof LocalTime t) return t;
        if (v instanceof LocalDateTime dt) return dt.toLocalTime();
        if (v instanceof java.sql.Timestamp ts) return ts.toLocalDateTime().toLocalTime();
        String s = String.valueOf(v);
        int i = s.indexOf('T');
        if (i >= 0 && s.length() >= i + 6) {
            try { return LocalTime.parse(s.substring(i + 1, Math.min(i + 9, s.length()))); }
            catch (RuntimeException ignored) { }
        }
        return null;
    }

    static double num(Object o) {
        if (o == null) return 0;
        if (o instanceof Number n) return n.doubleValue();
        try { return Double.parseDouble(String.valueOf(o)); } catch (RuntimeException e) { return 0; }
    }
}
