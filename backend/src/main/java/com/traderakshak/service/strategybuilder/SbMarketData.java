package com.traderakshak.service.strategybuilder;

import com.traderakshak.service.DhanHistoricalBackfillService;
import com.traderakshak.service.MarketCalendarService;
import com.traderakshak.util.DateUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.Writer;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

/**
 * The prices the Strategy Builder works on: the NSE daily candles already stored in
 * {@code broker_market_candles}, whichever broker filled them. Nothing is stored a second time.
 *
 * <p><b>Splits and bonuses.</b> Stored candles are as traded: a 1:2 split reads as a 50% fall, and a
 * backtest would book a stop-loss that never happened. With adjusted prices a split or bonus on record
 * ({@code broker_corporate_actions}) is taken out of the earlier candles, but only where the stored
 * prices really show the jump, because a broker may have sent them adjusted already. A jump nobody
 * recorded a reason for is not guessed at: the stock is left out and the report says so.
 *
 * <p><b>Days.</b> A trading day is one most stocks have a candle for. A working day with no candles at
 * all counts as missing, unless the exchange's holiday list explains it.
 */
@Component @RequiredArgsConstructor @Slf4j
public class SbMarketData {

    static final double MIN_COVERAGE = 95.0;
    /** An open this far from the previous close is a split, a bonus or a wrong price, not trading. */
    static final double JUMP = 1.5;
    private static final long CACHE_MS = 10 * 60_000;
    private static final String DAILY = "UPPER(COALESCE(candle_mode,''))='DAILY' AND exchange_segment='NSE_EQ' AND close>0";

    static final Map<String, String> INDEX = Map.of("NIFTY50", "NIFTY_50", "NIFTY100", "NIFTY_100", "NIFTY200", "NIFTY_200", "NIFTY500", "NIFTY_500");
    static final Map<String, String> LABEL = Map.of("NIFTY50", "Nifty 50", "NIFTY100", "Nifty 100", "NIFTY200", "Nifty 200", "NIFTY500", "Nifty 500");

    private final JdbcTemplate jdbc;
    private final MarketCalendarService calendar;

    /** One stock's daily candles, oldest first. */
    static final class Series {
        final List<LocalDate> date = new ArrayList<>();
        final List<double[]> bar = new ArrayList<>();          // open, high, low, close, volume
        /** First day of a jump with no split or bonus on record; null when there is none. */
        LocalDate jump;
        int size() { return date.size(); }
    }

    record Action(LocalDate ex, double factor) {}

    record Message(String code, String level, String message) {}

    /** What the coverage check found, and the prices it looked at. */
    record Coverage(Map<String, Object> report, List<String> included, LocalDate from, LocalDate to, String snapshotId,
                    boolean runnable, List<Message> messages, Map<String, Series> prices) {
        List<Message> warnings() { return messages.stream().filter(m -> m.level().equals("warning")).toList(); }
        String firstError() { return messages.stream().filter(m -> m.level().equals("error")).map(Message::message).findFirst().orElse("There is not enough price data for this run."); }
    }

    // ── Trading days ─────────────────────────────────────────────────────────

    private volatile TreeSet<LocalDate> sessions;
    private volatile long sessionsAt;

    @EventListener
    public void onDailyCandlesChanged(DhanHistoricalBackfillService.DailyCandlesChangedEvent e) { sessions = null; }

    /** Every settled trading day with stored prices. */
    TreeSet<LocalDate> sessions() {
        TreeSet<LocalDate> s = sessions;
        if (s != null && System.currentTimeMillis() - sessionsAt < CACHE_MS) return s;
        Map<LocalDate, Integer> stocks = new TreeMap<>();
        jdbc.query("SELECT trade_date, COUNT(*) FROM broker_market_candles WHERE " + DAILY + " GROUP BY trade_date", r -> {
            LocalDate d = date(r.getString(1));
            if (d != null) stocks.put(d, r.getInt(2));
        });
        LocalDate settled = calendar.lastSettledTradingDay();
        int[] sorted = stocks.values().stream().mapToInt(Integer::intValue).sorted().toArray();
        // A day only a few stocks have is a partial fetch, not a session.
        double enough = sorted.length == 0 ? 0 : sorted[sorted.length / 2] * 0.5;
        TreeSet<LocalDate> out = stocks.entrySet().stream().filter(x -> x.getValue() >= enough && !x.getKey().isAfter(settled))
            .map(Map.Entry::getKey).collect(Collectors.toCollection(TreeSet::new));
        sessions = out;
        sessionsAt = System.currentTimeMillis();
        return out;
    }

    /** Working days the exchange was open, so far as its holiday list tells, that have no prices. */
    List<LocalDate> missing(LocalDate from, LocalDate to) {
        Set<Integer> known = holidayYears();
        Set<LocalDate> have = sessions();
        List<LocalDate> out = new ArrayList<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            if (known.contains(d.getYear()) && !have.contains(d) && calendar.isTradingDay(d)) out.add(d);
        }
        return out;
    }

    private Set<Integer> holidayYears() { return calendar.holidays().stream().map(LocalDate::getYear).collect(Collectors.toSet()); }

    /** Days for the engine's calendar: the sessions there are, and the trading days of the next weeks. */
    List<String> engineCalendar() {
        TreeSet<LocalDate> all = new TreeSet<>(sessions());
        if (all.isEmpty()) return List.of();
        LocalDate last = all.last();
        for (LocalDate d = last.plusDays(1); !d.isAfter(last.plusDays(45)); d = d.plusDays(1)) if (calendar.isTradingDay(d)) all.add(d);
        return all.stream().map(LocalDate::toString).toList();
    }

    LocalDate nextTradingDay(LocalDate after) {
        LocalDate d = after.plusDays(1);
        for (int guard = 0; guard < 30 && !calendar.isTradingDay(d); guard++) d = d.plusDays(1);
        return d;
    }

    /** Trading days after {@code after}, up to and including {@code to}. */
    List<LocalDate> tradingDaysBetween(LocalDate after, LocalDate to) { return calendar.tradingDays(after.plusDays(1), to); }

    /** First day to load so indicators have settled by {@code from}: three times the longest look-back, as the specification asks. */
    static LocalDate warmUp(LocalDate from, String timeframe, int lookbackBars) { return from.minusDays((long) (lookbackBars * 3L * ("1W".equals(timeframe) ? 7 : 1.5)) + 30); }

    LocalDate lastSettled() { return calendar.lastSettledTradingDay(); }

    // ── Stocks ───────────────────────────────────────────────────────────────

    public List<String> universe(String id, List<String> picked) {
        String index = INDEX.get(id);
        if (index != null) return jdbc.queryForList("SELECT DISTINCT UPPER(TRIM(symbol)) FROM stock_index_membership WHERE index_key=? AND COALESCE(is_active,1)=1 ORDER BY 1", String.class, index);
        if ("FNO".equals(id)) return jdbc.queryForList("SELECT DISTINCT UPPER(TRIM(underlying_symbol)) FROM dhan_instruments WHERE exchange_segment='NSE_FNO' "
            + "AND instrument='FUTSTK' AND expiry_date>=? AND COALESCE(underlying_symbol,'')<>'' ORDER BY 1", String.class, DateUtil.todayDate().toString());
        return picked.stream().map(s -> s.trim().toUpperCase()).filter(s -> !s.isEmpty()).distinct().sorted().toList();
    }

    /** The lists a strategy can choose, with how many stocks each has now. */
    List<Map<String, Object>> universes() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (String id : List.of("NIFTY50", "NIFTY100", "NIFTY200", "NIFTY500", "FNO")) {
            int n = universe(id, List.of()).size();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("symbols", n);
            m.put("note", n == 0 ? "This list is not loaded yet. An administrator can fetch it in the Data Warehouse." : survivorship(id));
            out.add(m);
        }
        return out;
    }

    private static String survivorship(String id) {
        return ("FNO".equals(id) ? "Uses today's F&O stocks" : "Uses today's " + LABEL.get(id) + " members") + " for the whole period: past members are not stored, so results lean towards stocks that did well.";
    }

    public List<Map<String, Object>> search(String q) {
        TreeSet<LocalDate> s = sessions();
        if (s.isEmpty()) return List.of();
        String like = "%" + q.trim().toUpperCase().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        return jdbc.queryForList("SELECT c.symbol AS symbol, COALESCE(MAX(m.company_name), c.symbol) AS name FROM broker_market_candles c "
            + "LEFT JOIN stock_master m ON m.exchange='NSE' AND m.symbol=c.symbol WHERE c.trade_date=? AND UPPER(COALESCE(c.candle_mode,''))='DAILY' AND c.exchange_segment='NSE_EQ' "
            + "AND (UPPER(c.symbol) LIKE ? OR UPPER(COALESCE(m.company_name,'')) LIKE ?) GROUP BY c.symbol "
            + "ORDER BY (UPPER(c.symbol) LIKE ?) DESC, MAX(c.close*c.volume) DESC LIMIT 60", s.last().toString(), like, like, like.substring(1));
    }

    // ── Candles ──────────────────────────────────────────────────────────────

    Map<String, Series> load(List<String> symbols, LocalDate from, LocalDate to, boolean adjusted) {
        Set<LocalDate> real = sessions();
        Map<String, Series> out = new TreeMap<>();
        for (int i = 0; i < symbols.size(); i += 250) {
            List<String> chunk = symbols.subList(i, Math.min(i + 250, symbols.size()));
            jdbc.query(con -> {
                var ps = con.prepareStatement("SELECT DISTINCT ON (symbol, trade_date) symbol, trade_date, open, high, low, close, volume FROM broker_market_candles "
                    + "WHERE " + DAILY + " AND symbol=ANY(?) AND trade_date>=? AND trade_date<=? ORDER BY symbol, trade_date, updated_at DESC NULLS LAST, id DESC");
                ps.setArray(1, con.createArrayOf("text", chunk.toArray()));
                ps.setString(2, from.toString());
                ps.setString(3, to.toString());
                return ps;
            }, r -> {
                LocalDate d = date(r.getString(2));
                if (d == null || !real.contains(d)) return;
                // Stored as float4: 2256.1 reads back as 2256.10009765625. Rounding restores the exchange's price.
                double o = px(r.getDouble(3)), h = px(r.getDouble(4)), l = px(r.getDouble(5)), c = px(r.getDouble(6));
                if (o <= 0) o = c;
                h = Math.max(h, Math.max(o, c));
                l = l <= 0 ? Math.min(o, c) : Math.min(l, Math.min(o, c));
                Series s = out.computeIfAbsent(r.getString(1), k -> new Series());
                s.date.add(d);
                s.bar.add(new double[]{o, h, l, c, Math.rint(r.getDouble(7))});
            });
        }
        Map<String, List<Action>> actions = actions(symbols);
        out.forEach((symbol, s) -> adjust(s, actions.getOrDefault(symbol, List.of()), adjusted));
        return out;
    }

    private static double px(double x) { return Math.round(x * 100.0) / 100.0; }

    private static LocalDate date(String s) {
        try { return LocalDate.parse(s.substring(0, 10)); } catch (Exception e) { return null; }
    }

    /**
     * Takes recorded splits and bonuses out of the candles before them and marks a jump without one.
     * An action is used on the first candle from its ex-date on, and only when that candle's open sits
     * closer to the split price than to the last close. Otherwise the stored prices have it already.
     */
    static void adjust(Series s, List<Action> actions, boolean adjusted) {
        double[] factor = new double[s.size()];
        Arrays.fill(factor, 1);
        boolean any = false;
        for (int i = 1; i < s.size(); i++) {
            double ratio = s.bar.get(i - 1)[3] / s.bar.get(i)[0];
            LocalDate before = s.date.get(i - 1), day = s.date.get(i);
            Action a = actions.stream().filter(x -> x.ex().isAfter(before) && !x.ex().isAfter(day)
                && Math.abs(Math.log(ratio / x.factor())) < Math.abs(Math.log(ratio))).findFirst().orElse(null);
            double left = a == null ? ratio : ratio / a.factor();
            if (a != null) { factor[i] = a.factor(); any = true; }
            if ((left > JUMP || left < 1 / JUMP) && s.jump == null) s.jump = day;
        }
        if (!adjusted || !any) return;
        double f = 1;
        for (int i = s.size() - 1; i >= 0; i--) {
            if (f != 1) {
                double[] b = s.bar.get(i);
                for (int k = 0; k < 4; k++) b[k] = px(b[k] / f);
                b[4] = Math.rint(b[4] * f);
            }
            f *= factor[i];
        }
    }

    private Map<String, List<Action>> actions(List<String> symbols) {
        Map<String, List<Action>> out = new HashMap<>();
        Set<String> seen = new HashSet<>();                      // two brokers may each have sent the same one
        jdbc.query(con -> {
            var ps = con.prepareStatement("SELECT UPPER(TRIM(symbol)), action_type, ex_date::text, ratio_text FROM broker_corporate_actions WHERE UPPER(TRIM(symbol))=ANY(?)");
            ps.setArray(1, con.createArrayOf("text", symbols.toArray()));
            return ps;
        }, r -> {
            LocalDate ex = r.getString(3) == null ? null : date(r.getString(3));
            double f = factor(r.getString(2), r.getString(4));
            if (ex != null && f > 1 && seen.add(r.getString(1) + ex + f)) out.computeIfAbsent(r.getString(1), k -> new ArrayList<>()).add(new Action(ex, f));
        });
        return out;
    }

    /**
     * How many shares one share became. Split "10:2" (face value 10 to 2) and "1:5" (one into five) are
     * both 5. Bonus "1:2" is one new share for two held: 1.5. Anything else is 1, which changes nothing.
     */
    static double factor(String type, String ratio) {
        var m = java.util.regex.Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*(?::|/|for|to)\\s*(\\d+(?:\\.\\d+)?)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(ratio == null ? "" : ratio);
        if (type == null || !m.find()) return 1;
        double a = Double.parseDouble(m.group(1)), b = Double.parseDouble(m.group(2));
        if (a <= 0 || b <= 0) return 1;
        String t = type.toUpperCase();
        if (t.contains("SPLIT") || t.contains("SUB-DIVISION") || t.contains("SUB DIVISION")) return Math.max(a, b) / Math.min(a, b);
        if (t.contains("BONUS")) return (a + b) / b;
        return 1;
    }

    // ── Coverage ─────────────────────────────────────────────────────────────

    /** The dates of a range preset, ending on the last session with prices. The page works them out the same way. */
    static LocalDate[] range(String preset, String from, String to, LocalDate end) {
        Integer months = Map.of("1M", 1, "3M", 3, "6M", 6, "1Y", 12, "2Y", 24, "3Y", 36, "5Y", 60).get(String.valueOf(preset));
        if (months == null) {
            try { return new LocalDate[]{LocalDate.parse(from), LocalDate.parse(to)}; }
            catch (Exception e) { throw new SbException(422, "Pick a custom start and end date."); }
        }
        return new LocalDate[]{end.withDayOfMonth(1).minusMonths(months).plusDays(end.getDayOfMonth()), end};
    }

    Coverage coverage(String universe, List<String> picked, String timeframe, LocalDate from, LocalDate to, boolean adjusted, int lookbackBars) {
        TreeSet<LocalDate> all = sessions();
        List<Message> msgs = new ArrayList<>();
        if (all.isEmpty()) msgs.add(new Message("V07", "error", "There are no stored prices yet. An administrator can fetch them in the Data Warehouse."));
        else if (from.isBefore(all.first()) || to.isAfter(all.last()))
            msgs.add(new Message("V07", "error", "Stored prices run from " + all.first() + " to " + all.last() + ". Choose dates inside that range."));
        if (!from.isBefore(to)) msgs.add(new Message("V20", "error", "Start date must be before end date."));
        List<String> symbols = universe(universe, picked);
        if (symbols.isEmpty()) msgs.add(new Message("V07", "error", (LABEL.containsKey(universe) ? "The " + LABEL.get(universe) + " list" : "This stock list") + " is empty. Choose another, or ask an administrator to load it in the Data Warehouse."));

        boolean possible = msgs.isEmpty();
        TreeSet<LocalDate> days = new TreeSet<>();
        if (possible) { days.addAll(all.subSet(from, true, to, true)); days.addAll(missing(from, to)); }
        LocalDate warm = warmUp(from, timeframe, lookbackBars);
        Map<String, Series> prices = possible ? load(symbols, warm, to, adjusted) : Map.of();

        List<Map<String, Object>> rows = new ArrayList<>();
        List<String> included = new ArrayList<>(), thin = new ArrayList<>(), jumps = new ArrayList<>();
        double sum = 0;
        for (String symbol : symbols) {
            Series s = prices.get(symbol);
            List<LocalDate> have = s == null ? List.of() : s.date.stream().filter(d -> !d.isBefore(from)).toList();
            double pct = days.isEmpty() ? 0 : 100.0 * have.size() / days.size();
            boolean enough = possible && pct >= MIN_COVERAGE, jumped = s != null && s.jump != null;
            if (enough && jumped) jumps.add(symbol + " (" + s.jump + ")");
            if (!enough) thin.add(symbol);
            boolean in = enough && !(adjusted && jumped);
            if (in) included.add(symbol);
            sum += pct;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("symbol", symbol);
            row.put("coveragePct", pct);
            row.put("firstBar", have.isEmpty() ? null : have.get(0).toString());
            row.put("lastBar", have.isEmpty() ? null : have.get(have.size() - 1).toString());
            row.put("missingIntervals", possible ? gaps(days, new HashSet<>(have)) : List.of());
            row.put("included", in);
            rows.add(row);
        }
        if (possible) {
            if (included.isEmpty()) msgs.add(new Message("V07", "error", "No stock in this list has enough price history for this period. Choose a shorter period or another list."));
            else {
                if (!thin.isEmpty()) msgs.add(new Message("V10", "warning", count(thin, "left out for missing prices") + ": " + few(thin) + "."));
                if (!jumps.isEmpty() && adjusted) msgs.add(new Message("V28", "warning", count(jumps, "left out") + " because the price jumps overnight with no split or bonus on record: " + few(jumps) + ". Add the split under Data Warehouse > Corporate Actions to include them."));
                if (!jumps.isEmpty() && !adjusted) msgs.add(new Message("V28", "warning", "Prices are as traded. " + count(jumps, "jump") + " overnight, which may be a split and would show as a false gain or loss: " + few(jumps) + "."));
                if (LABEL.containsKey(universe) || "FNO".equals(universe)) msgs.add(new Message("V31", "warning", survivorship(universe)));
                if (warm.isBefore(all.first())) msgs.add(new Message("V23", "warning", "Indicators need history from before the first stored price (" + all.first() + "); the earliest signals may come late."));
                Set<Integer> years = days.stream().map(LocalDate::getYear).collect(Collectors.toCollection(TreeSet::new));
                years.removeAll(holidayYears());
                if (!years.isEmpty()) msgs.add(new Message("V32", "warning", "The exchange holiday list for " + years.stream().map(String::valueOf).collect(Collectors.joining(", ")) + " is not stored, so a day missing for every stock would not be noticed."));
            }
        }
        Map<String, Series> used = new TreeMap<>(prices);
        used.keySet().retainAll(included);
        String snapshot = snapshot(timeframe, from, to, adjusted, used);
        boolean runnable = msgs.stream().noneMatch(m -> m.level().equals("error"));

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("dataSource", source(adjusted));
        report.put("snapshotId", snapshot);
        report.put("timeframe", timeframe);
        report.put("from", from.toString());
        report.put("to", to.toString());
        report.put("expectedBars", days.size());
        report.put("overallCoveragePct", symbols.isEmpty() ? 0 : sum / symbols.size());
        report.put("symbols", rows);
        report.put("messages", msgs);
        report.put("runnable", runnable);
        return new Coverage(report, included, from, to, snapshot, runnable, msgs, used);
    }

    static String source(boolean adjusted) { return adjusted ? "NSE daily candles, adjusted for recorded splits and bonuses" : "NSE daily candles, as traded"; }

    private static String count(List<String> x, String what) { return x.size() + (x.size() == 1 ? " stock " : " stocks ") + what; }
    private static String few(List<String> x) { return x.size() <= 8 ? String.join(", ", x) : String.join(", ", x.subList(0, 8)) + " and " + (x.size() - 8) + " more"; }

    private static List<Map<String, String>> gaps(TreeSet<LocalDate> days, Set<LocalDate> have) {
        List<Map<String, String>> out = new ArrayList<>();
        LocalDate start = null, prev = null;
        for (LocalDate d : days) {
            if (!have.contains(d)) { if (start == null) start = d; prev = d; }
            else if (start != null) { out.add(Map.of("from", start.toString(), "to", prev.toString())); start = null; }
        }
        if (start != null) out.add(Map.of("from", start.toString(), "to", prev.toString()));
        return out;
    }

    /** Named by its content: the same name means the same prices, and a corrected candle gives another name. */
    static String snapshot(String timeframe, LocalDate from, LocalDate to, boolean adjusted, Map<String, Series> prices) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            ByteBuffer b = ByteBuffer.allocate(48);
            for (var e : new TreeMap<>(prices).entrySet()) {
                sha.update(e.getKey().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                for (int i = 0; i < e.getValue().size(); i++) {
                    b.clear();
                    b.putLong(e.getValue().date.get(i).toEpochDay());
                    for (double x : e.getValue().bar.get(i)) b.putDouble(x);
                    sha.update(b.array());
                }
            }
            return "nse-" + timeframe + "-" + from + "-" + to + (adjusted ? "-adj-" : "-raw-") + HexFormat.of().formatHex(sha.digest()).substring(0, 12);
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    /** The price lines of a job: ["TCS",[time, open, high, low, close, volume, …]]. */
    static void write(Writer out, Map<String, Series> prices) throws IOException {
        StringBuilder line = new StringBuilder();
        for (var e : prices.entrySet()) {
            line.setLength(0);
            line.append("[\"").append(e.getKey().replace("\\", "\\\\").replace("\"", "\\\"")).append("\",[");
            Series s = e.getValue();
            for (int i = 0; i < s.size(); i++) {
                if (i > 0) line.append(',');
                line.append(s.date.get(i).toEpochDay() * 86_400_000L);
                double[] b = s.bar.get(i);
                for (double x : b) { line.append(','); if (x == Math.rint(x) && Math.abs(x) < 1e15) line.append((long) x); else line.append(x); }
            }
            out.append(line).append("]]\n");
        }
    }

}
