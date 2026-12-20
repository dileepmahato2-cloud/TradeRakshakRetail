package com.traderakshak.service.chart;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.temporal.TemporalAdjusters;
import java.util.*;

/**
 * The Chart's prices from the market data the app already stores ({@code broker_market_candles}, filled by the
 * Market Data broker's daily, hourly and 1-minute fetches). Nothing is generated: a stock or a timeframe with no
 * stored bars simply has none.
 * <ul>
 *   <li>1D: the stored daily bars. A session that has hourly bars but no daily bar (a missed daily fetch) is put
 *       together from its hourly bars, so the gap does not show as a missing day.</li>
 *   <li>1W, 1M: grouped from those days (week from Monday, calendar month).</li>
 *   <li>1H: the stored hourly bars (09:15, 10:15 ... 15:15).</li>
 *   <li>1m, 5m, 15m: the stored 1-minute bars, grouped from 09:15. Few stocks have 1-minute data.</li>
 * </ul>
 * Only data at or before {@code until} is used, so the data-lag cut-off ({@link ChartService#until}) holds.
 */
@Component
public class StoredChartDataProvider implements ChartDataProvider {

    static final LocalTime OPEN = LocalTime.of(9, 15);
    static final LocalTime CLOSE = LocalTime.of(15, 30);
    private static final long SYMBOLS_TTL_MS = 15 * 60_000L;

    private final JdbcTemplate jdbc;
    private volatile List<ChartSymbol> symbols = List.of();
    private volatile Map<String, ChartSymbol> bySymbol = Map.of();
    private volatile long symbolsAt;

    public StoredChartDataProvider(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override public String id() { return "stored"; }
    @Override public String label() { return "Stored market data"; }
    @Override public boolean demo() { return false; }

    /** Every stock with stored daily or hourly bars, by symbol, with its NSE name when the instrument list has one. */
    @Override
    public List<ChartSymbol> symbols() {
        refreshSymbols();
        return symbols;
    }

    @Override
    public Optional<ChartSymbol> find(String symbol) {
        refreshSymbols();
        return Optional.ofNullable(bySymbol.get(symbol == null ? "" : symbol.trim().toUpperCase(Locale.ROOT)));
    }

    private void refreshSymbols() {
        if (System.currentTimeMillis() - symbolsAt < SYMBOLS_TTL_MS && !symbols.isEmpty()) return;
        synchronized (this) {
            if (System.currentTimeMillis() - symbolsAt < SYMBOLS_TTL_MS && !symbols.isEmpty()) return;
            List<ChartSymbol> out = new ArrayList<>();
            jdbc.query(
                "SELECT s.symbol, n.name FROM (SELECT DISTINCT UPPER(TRIM(symbol)) AS symbol FROM broker_market_candles "
              + "WHERE symbol IS NOT NULL AND TRIM(symbol) <> '' AND interval_key IN (0, 60)) s "
              + "LEFT JOIN (SELECT UPPER(TRIM(underlying_symbol)) AS sym, "
              + "MAX(COALESCE(NULLIF(TRIM(display_name),''), NULLIF(TRIM(symbol_name),''))) AS name FROM dhan_instruments "
              + "WHERE UPPER(COALESCE(exchange_segment,'')) = 'NSE_EQ' AND UPPER(COALESCE(instrument,'')) = 'EQUITY' GROUP BY 1) n "
              + "ON n.sym = s.symbol ORDER BY s.symbol",
                rs -> {
                    String sym = rs.getString(1), name = rs.getString(2);
                    out.add(new ChartSymbol(sym, name == null || name.isBlank() ? sym : name.trim(), "NSE"));
                });
            Map<String, ChartSymbol> map = new HashMap<>(out.size() * 2);
            for (ChartSymbol s : out) map.put(s.symbol(), s);
            symbols = List.copyOf(out);
            bySymbol = map;
            symbolsAt = System.currentTimeMillis();
        }
    }

    @Override
    public Page bars(String symbol, ChartTimeframe tf, LocalDateTime before, LocalDateTime until, int limit) {
        String key = symbol == null ? "" : symbol.trim().toUpperCase(Locale.ROOT);
        if (find(key).isEmpty()) return null;
        List<ChartBar> all = new ArrayList<>();
        List<Boolean> partial = new ArrayList<>();
        switch (tf) {
            case D1, W1, MN1 -> group(tf, days(key, null, until), until, all, partial);
            case H1 -> intraday(minuteRows(key, 60, null, until), 60, until, all, partial);
            default -> intraday(minuteRows(key, 1, null, until), tf.minutes, until, all, partial);
        }
        return page(all, partial, before, limit);
    }

    /**
     * Stored candles of one width for the Scanner. Daily is what the chart shows (stored daily bars, and sessions
     * put together from hourly bars where no daily bar is stored). An intraday width is read exactly as stored,
     * never built here: the rule engine builds longer widths, closed candles only.
     */
    @Override
    public Page storedBars(String symbol, String code, LocalDateTime until, int limit) {
        String key = symbol == null ? "" : symbol.trim().toUpperCase(Locale.ROOT);
        if (find(key).isEmpty()) return null;
        if ("1D".equals(code)) return bars(key, ChartTimeframe.D1, until.plusDays(1), until, limit);
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("([1-9][0-9]{0,2})(m|h)").matcher(code == null ? "" : code);
        if (!m.matches()) return null;
        int minutes = Integer.parseInt(m.group(1)) * ("h".equals(m.group(2)) ? 60 : 1);
        if (minutes > 375) return null;
        List<Bar> rows = minuteRows(key, minutes, null, until);
        List<Bar> last = rows.subList(Math.max(0, rows.size() - Math.max(1, limit)), rows.size());
        List<ChartBar> out = new ArrayList<>(last.size());
        for (Bar b : last) out.add(new ChartBar(b.start(), b.o(), b.h(), b.l(), b.c(), b.v()));
        boolean partial = false;
        if (!last.isEmpty()) {
            Bar b = last.get(last.size() - 1);
            LocalDateTime end = b.start().plusMinutes(minutes);
            LocalDateTime close = b.start().toLocalDate().atTime(CLOSE);
            partial = until.isBefore(end.isAfter(close) ? close : end);
        }
        return new Page(out, rows.size() > last.size(), partial);
    }

    // ── Days ─────────────────────────────────────────────────────────────────

    /** One session: its date and OHLCV. {@code throughClose} false = built from hourly bars that do not reach 15:30. */
    record Day(LocalDate date, double o, double h, double l, double c, long v, boolean throughClose) {}

    /** Every session up to {@code until}, oldest first: stored daily bars, else the session put together from hourly bars. */
    List<Day> days(String key, LocalDate from, LocalDateTime until) {
        String last = until.toLocalDate().toString();
        TreeMap<LocalDate, Day> out = new TreeMap<>();
        jdbc.query(
            "SELECT DISTINCT ON (trade_date) trade_date, open, high, low, close, CAST(ROUND(COALESCE(total_volume, volume, 0)) AS bigint) "
          + "FROM broker_market_candles WHERE UPPER(COALESCE(symbol,'')) = ? AND UPPER(COALESCE(candle_mode,'')) = 'DAILY' "
          + "AND trade_date <= ? AND trade_date >= ? AND close > 0 ORDER BY trade_date, updated_at DESC NULLS LAST, id DESC",
            rs -> {
                LocalDate d = LocalDate.parse(rs.getString(1));
                // Today's daily bar counts only once the session has closed by `until`.
                if (d.equals(until.toLocalDate()) && until.toLocalTime().isBefore(CLOSE)) return;
                double c = positiveOr(rs.getDouble(5), 0);
                out.put(d, new Day(d, positiveOr(rs.getDouble(2), c), positiveOr(rs.getDouble(3), c), positiveOr(rs.getDouble(4), c), c, rs.getLong(6), true));
            }, key, last, floor(from));
        // Sessions with hourly bars and no daily bar, from the hours that started before `until`.
        List<Bar> hours = minuteRows(key, 60, from, until);
        Map<LocalDate, List<Bar>> byDay = new TreeMap<>();
        for (Bar b : hours) if (!out.containsKey(b.start().toLocalDate())) byDay.computeIfAbsent(b.start().toLocalDate(), k -> new ArrayList<>()).add(b);
        for (Map.Entry<LocalDate, List<Bar>> e : byDay.entrySet()) {
            List<Bar> hs = e.getValue();
            double hi = Double.NEGATIVE_INFINITY, lo = Double.POSITIVE_INFINITY;
            long vol = 0;
            for (Bar b : hs) { hi = Math.max(hi, b.h()); lo = Math.min(lo, b.l()); vol += b.v(); }
            Bar lastHour = hs.get(hs.size() - 1);
            boolean done = !lastHour.start().plusMinutes(60).isBefore(e.getKey().atTime(CLOSE)) && !until.isBefore(e.getKey().atTime(CLOSE));
            out.put(e.getKey(), new Day(e.getKey(), hs.get(0).o(), hi, lo, lastHour.c(), vol, done));
        }
        return new ArrayList<>(out.values());
    }

    static void group(ChartTimeframe tf, List<Day> days, LocalDateTime until, List<ChartBar> all, List<Boolean> partial) {
        ChartBar cur = null;
        Object curKey = null;
        LocalDate curLast = null;
        for (Day d : days) {
            ChartBar b = new ChartBar(d.date().atStartOfDay(), d.o(), d.h(), d.l(), d.c(), d.v());
            if (tf == ChartTimeframe.D1) { all.add(b); partial.add(!d.throughClose()); continue; }
            Object k = tf == ChartTimeframe.W1 ? d.date().with(DayOfWeek.MONDAY) : YearMonth.from(d.date());
            if (!k.equals(curKey)) {
                if (cur != null) { all.add(cur); partial.add(periodOpen(tf, curLast, until)); }
                cur = b; curKey = k;
            } else {
                cur = new ChartBar(cur.start(), cur.open(), Math.max(cur.high(), b.high()), Math.min(cur.low(), b.low()), b.close(), cur.volume() + b.volume());
            }
            curLast = d.date();
        }
        if (cur != null) { all.add(cur); partial.add(periodOpen(tf, curLast, until)); }
    }

    /** A week or month is in progress until its last weekday's close. */
    static boolean periodOpen(ChartTimeframe tf, LocalDate anyDay, LocalDateTime until) {
        LocalDate last = tf == ChartTimeframe.W1 ? anyDay.with(DayOfWeek.FRIDAY) : anyDay.with(TemporalAdjusters.lastDayOfMonth());
        while (last.getDayOfWeek() == DayOfWeek.SATURDAY || last.getDayOfWeek() == DayOfWeek.SUNDAY) last = last.minusDays(1);
        return until.isBefore(last.atTime(CLOSE));
    }

    // ── Intraday ─────────────────────────────────────────────────────────────

    record Bar(LocalDateTime start, double o, double h, double l, double c, long v) {}

    /** Stored bars of one interval in minutes (1 or 60) that started before {@code until}, oldest first. */
    List<Bar> minuteRows(String key, int interval, LocalDate from, LocalDateTime until) {
        List<Bar> out = new ArrayList<>();
        jdbc.query(
            "SELECT DISTINCT ON (candle_time) candle_time, open, high, low, close, CAST(ROUND(COALESCE(volume, 0)) AS bigint) FROM broker_market_candles "
          + "WHERE UPPER(COALESCE(symbol,'')) = ? AND interval_key = ? AND UPPER(COALESCE(candle_mode,'')) = 'INTRADAY' "
          + "AND trade_date <= ? AND trade_date >= ? AND close > 0 ORDER BY candle_time, updated_at DESC NULLS LAST, id DESC",
            rs -> {
                LocalDateTime t = toTime(rs.getObject(1));
                if (t == null || !t.isBefore(until)) return;
                double c = positiveOr(rs.getDouble(5), 0);
                out.add(new Bar(t, positiveOr(rs.getDouble(2), c), positiveOr(rs.getDouble(3), c), positiveOr(rs.getDouble(4), c), c, rs.getLong(6)));
            }, key, interval, until.toLocalDate().toString(), floor(from));
        return out;
    }

    /**
     * Groups the stored {@code src} bars into buckets of {@code k} minutes counted from 09:15. A bucket whose
     * time has not all passed by {@code until} is the bar in progress.
     */
    static void intraday(List<Bar> src, int k, LocalDateTime until, List<ChartBar> all, List<Boolean> partial) {
        ChartBar cur = null;
        LocalDateTime curEnd = null;
        for (Bar b : src) {
            LocalDateTime open = b.start().toLocalDate().atTime(OPEN);
            long off = java.time.Duration.between(open, b.start()).toMinutes();
            if (off < 0) continue;
            LocalDateTime start = open.plusMinutes(off / k * k);
            LocalDateTime end = start.plusMinutes(k);
            LocalDateTime close = b.start().toLocalDate().atTime(CLOSE);
            if (end.isAfter(close)) end = close;
            if (cur == null || !cur.start().equals(start)) {
                if (cur != null) { all.add(cur); partial.add(until.isBefore(curEnd)); }
                cur = new ChartBar(start, b.o(), b.h(), b.l(), b.c(), b.v());
                curEnd = end;
            } else {
                cur = new ChartBar(cur.start(), cur.open(), Math.max(cur.high(), b.h()), Math.min(cur.low(), b.l()), b.c(), cur.volume() + b.v());
            }
        }
        if (cur != null) { all.add(cur); partial.add(until.isBefore(curEnd)); }
    }

    // ── Paging ───────────────────────────────────────────────────────────────

    /** The last {@code limit} bars that start before {@code before}. */
    static Page page(List<ChartBar> all, List<Boolean> partial, LocalDateTime before, int limit) {
        int end = 0;
        while (end < all.size() && all.get(end).start().isBefore(before)) end++;
        int from = Math.max(0, end - limit);
        boolean lastPartial = end > 0 && end == all.size() && partial.get(end - 1);
        return new Page(new ArrayList<>(all.subList(from, end)), from > 0, lastPartial);
    }

    /** Only the last few weeks: a quote needs two sessions, not the whole history. */
    @Override
    public List<ChartBar> recentDays(String symbol, LocalDateTime until, int n) {
        String key = symbol == null ? "" : symbol.trim().toUpperCase(Locale.ROOT);
        if (find(key).isEmpty()) return List.of();
        List<ChartBar> all = new ArrayList<>();
        List<Boolean> partial = new ArrayList<>();
        group(ChartTimeframe.D1, days(key, until.toLocalDate().minusDays(Math.max(21, n * 3L)), until), until, all, partial);
        return all.subList(Math.max(0, all.size() - n), all.size());
    }

    /** trade_date is text yyyy-MM-dd, so a missing floor compares below every date. */
    private static String floor(LocalDate from) { return from == null ? "0000-00-00" : from.toString(); }

    /** Prices are stored as 4-byte reals (1575.6 reads back as 1575.5999...): round to paise. */
    private static double positiveOr(double v, double fallback) { return Math.round((v > 0 ? v : fallback) * 100.0) / 100.0; }

    private static LocalDateTime toTime(Object o) {
        if (o == null) return null;
        if (o instanceof Timestamp ts) return ts.toLocalDateTime();
        if (o instanceof LocalDateTime t) return t;
        String s = o.toString().trim().replace(' ', 'T');
        try { return LocalDateTime.parse(s.length() > 19 ? s.substring(0, 19) : s); } catch (Exception e) { return null; }
    }
}
