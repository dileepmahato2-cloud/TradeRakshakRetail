package com.traderakshak.service.scanner;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.service.scanner.ScanModel.Expr;
import com.traderakshak.service.scanner.ScanModel.Group;
import com.traderakshak.service.MarketCalendarService;
import com.traderakshak.util.DateUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Array;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The Chartink-style scanner: universes, candle loading, the scan, and saved strategies.
 *
 * <p>Candles come from {@code broker_market_candles} (daily, NSE_EQ), the app's one master table
 * for daily bars whichever broker filled it. During market hours today's bar is taken from the
 * live quote, so "today" means today and not the last stored close. Symbols are loaded in chunks
 * so a full-market scan stays within the small server's heap.
 */
@Slf4j
@Service
public class ScannerService {

    /** About three years of sessions: enough for weekly/monthly EMAs to settle. */
    static final int HISTORY_CALENDAR_DAYS = 1100;
    static final int CHUNK = 250;
    static final int MAX_ROWS = 2000;

    public static final List<String> UNIVERSES = List.of("ALL_CASH", "FNO", "NIFTY_50", "NIFTY_500", "WATCHLIST");

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final MarketCalendarService calendar;

    public ScannerService(JdbcTemplate jdbc, ObjectMapper mapper, MarketCalendarService calendar) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.calendar = calendar;
    }

    // ── Catalogue ────────────────────────────────────────────────────────────

    public Map<String, Object> catalogue(long userId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("indicators", ScanModel.INDICATORS);
        out.put("price_fields", ScanModel.PRICE_FIELDS);
        out.put("operators", ScanModel.OPERATORS);
        out.put("timeframes", List.of(Map.of("key", "D", "label", "Daily"), Map.of("key", "W", "label", "Weekly"),
            Map.of("key", "M", "label", "Monthly")));
        List<Map<String, Object>> universes = new ArrayList<>();
        universes.add(universeInfo("ALL_CASH", "All NSE cash stocks", countOrNull("ALL_CASH")));
        universes.add(universeInfo("FNO", "F&O stocks", countOrNull("FNO")));
        universes.add(universeInfo("NIFTY_50", "Nifty 50", countOrNull("NIFTY_50")));
        universes.add(universeInfo("NIFTY_500", "Nifty 500", countOrNull("NIFTY_500")));
        out.put("universes", universes);
        out.put("watchlists", jdbc.queryForList(
            "SELECT w.id, w.name, (SELECT COUNT(*) FROM watchlist_items i WHERE i.watchlist_id = w.id) AS stocks "
          + "FROM watchlists w WHERE w.user_id = ? ORDER BY w.name", userId));
        return out;
    }

    private static Map<String, Object> universeInfo(String key, String label, Integer count) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("label", label);
        m.put("stocks", count);
        return m;
    }

    private Integer countOrNull(String universe) {
        try {
            return symbols(universe, null, 0L).size();
        } catch (Exception e) {
            log.warn("[Scanner] Could not count universe {}: {}", universe, e.getMessage());
            return null;
        }
    }

    // ── Universes ────────────────────────────────────────────────────────────

    List<String> symbols(String universe, Long watchlistId, long userId) {
        LocalDate today = DateUtil.todayDate();
        return switch (universe) {
            case "FNO" -> jdbc.queryForList(
                "SELECT DISTINCT UPPER(TRIM(underlying_symbol)) FROM dhan_instruments "
              + "WHERE exchange_segment = 'NSE_FNO' AND instrument = 'FUTSTK' AND expiry_date >= ? "
              + "AND COALESCE(underlying_symbol,'') <> '' ORDER BY 1", String.class, today.toString());
            case "NIFTY_50", "NIFTY_500" -> jdbc.queryForList(
                "SELECT DISTINCT UPPER(TRIM(symbol)) FROM stock_index_membership "
              + "WHERE index_key = ? AND COALESCE(is_active,1) = 1 ORDER BY 1", String.class, universe);
            case "WATCHLIST" -> {
                if (watchlistId == null) yield List.of();
                yield jdbc.queryForList(
                    "SELECT DISTINCT UPPER(TRIM(i.symbol)) FROM watchlist_items i JOIN watchlists w ON w.id = i.watchlist_id "
                  + "WHERE w.id = ? AND w.user_id = ? ORDER BY 1", String.class, watchlistId, userId);
            }
            default -> {
                // Every NSE cash symbol with a daily bar in the last two weeks of stored data -
                // listed and trading, without a 500 cap.
                String last = jdbc.queryForObject(
                    "SELECT MAX(trade_date) FROM broker_market_candles WHERE candle_mode = 'DAILY' AND exchange_segment = 'NSE_EQ'",
                    String.class);
                if (last == null) yield List.of();
                String from = LocalDate.parse(last).minusDays(14).toString();
                yield jdbc.queryForList(
                    "SELECT DISTINCT symbol FROM broker_market_candles WHERE candle_mode = 'DAILY' "
                  + "AND exchange_segment = 'NSE_EQ' AND trade_date >= ? AND COALESCE(symbol,'') <> '' ORDER BY 1",
                    String.class, from);
            }
        };
    }

    // ── Candles ──────────────────────────────────────────────────────────────

    /** Daily candles for a chunk of symbols, oldest first, one bar per session. */
    Map<String, Candles> loadDaily(List<String> syms, LocalDate from) {
        Map<String, List<double[]>> rows = new HashMap<>();
        Map<String, List<LocalDate>> dates = new HashMap<>();
        jdbc.query(con -> {
            var ps = con.prepareStatement(
                "SELECT DISTINCT ON (symbol, trade_date) symbol, trade_date, open, high, low, close, volume "
              + "FROM broker_market_candles WHERE candle_mode = 'DAILY' AND exchange_segment = 'NSE_EQ' "
              + "AND symbol = ANY(?) AND trade_date >= ? AND close > 0 "
              + "ORDER BY symbol, trade_date, updated_at DESC NULLS LAST, id DESC");
            Array arr = con.createArrayOf("text", syms.toArray());
            ps.setArray(1, arr);
            ps.setString(2, from.toString());
            return ps;
        }, rs -> {
            String s = rs.getString(1);
            LocalDate d;
            try { d = LocalDate.parse(rs.getString(2)); } catch (Exception e) { return; }
            // Stored as REAL (float4): 2256.1 reads back as 2256.10009765625. Prices are tick-size
            // multiples and volumes whole shares, so rounding restores the exchange's figure.
            double o = px(rs.getDouble(3)), h = px(rs.getDouble(4)), l = px(rs.getDouble(5)), c = px(rs.getDouble(6));
            double v = Math.rint(rs.getDouble(7));
            if (o <= 0) o = c;
            if (h <= 0) h = Math.max(o, c);
            if (l <= 0) l = Math.min(o, c);
            rows.computeIfAbsent(s, k -> new ArrayList<>()).add(new double[]{o, h, l, c, v});
            dates.computeIfAbsent(s, k -> new ArrayList<>()).add(d);
        });
        Map<String, Candles> out = new HashMap<>();
        rows.forEach((s, list) -> {
            int n = list.size();
            LocalDate[] d = dates.get(s).toArray(new LocalDate[0]);
            double[] o = new double[n], h = new double[n], l = new double[n], c = new double[n], v = new double[n];
            for (int i = 0; i < n; i++) {
                double[] r = list.get(i);
                o[i] = r[0]; h[i] = r[1]; l[i] = r[2]; c[i] = r[3]; v[i] = r[4];
            }
            out.put(s, new Candles(d, o, h, l, c, v));
        });
        return out;
    }

    private static double px(double x) {
        return Math.round(x * 100.0) / 100.0;
    }

    /**
     * Today's bar from the live quote, for symbols whose last trade was today. Only while a session
     * is open or just closed and not yet stored; a stale quote is never passed off as today.
     */
    Map<String, double[]> liveBars(List<String> syms, LocalDate today) {
        Map<String, double[]> out = new HashMap<>();
        jdbc.query(con -> {
            var ps = con.prepareStatement(
                "SELECT DISTINCT ON (UPPER(symbol)) UPPER(symbol), open_price, high_price, low_price, "
              + "COALESCE(NULLIF(last_traded_price,0), current_price), volume, last_trade_time "
              + "FROM live_price_quotes WHERE UPPER(symbol) = ANY(?) AND exchange_segment = 'NSE_EQ' "
              + "ORDER BY UPPER(symbol), last_trade_time DESC NULLS LAST");
            ps.setArray(1, con.createArrayOf("text", syms.toArray()));
            return ps;
        }, rs -> {
            String ltt = rs.getString(7);
            if (ltt == null || ltt.length() < 10 || !ltt.startsWith(today.toString())) return;
            double c = px(rs.getDouble(5));
            if (c <= 0) return;
            double o = px(rs.getDouble(2)), h = px(rs.getDouble(3)), l = px(rs.getDouble(4));
            if (o <= 0) o = c;
            h = Math.max(h, Math.max(o, c));
            l = l <= 0 ? Math.min(o, c) : Math.min(l, Math.min(o, c));
            out.put(rs.getString(1), new double[]{o, h, l, c, Math.rint(rs.getDouble(6))});
        });
        return out;
    }

    private static Candles append(Candles c, LocalDate d, double[] bar) {
        int n = c.size();
        LocalDate[] dd = java.util.Arrays.copyOf(c.date, n + 1);
        double[] o = java.util.Arrays.copyOf(c.open, n + 1), h = java.util.Arrays.copyOf(c.high, n + 1),
            l = java.util.Arrays.copyOf(c.low, n + 1), cl = java.util.Arrays.copyOf(c.close, n + 1),
            v = java.util.Arrays.copyOf(c.volume, n + 1);
        dd[n] = d; o[n] = bar[0]; h[n] = bar[1]; l[n] = bar[2]; cl[n] = bar[3]; v[n] = bar[4];
        return new Candles(dd, o, h, l, cl, v);
    }

    // ── Scan ─────────────────────────────────────────────────────────────────

    public record ScanRequest(JsonNode definition, String universe, Long watchlistId, boolean includeLive,
                              List<String> onlySymbols) {}

    public Map<String, Object> scan(ScanRequest req, long userId) {
        long t0 = System.currentTimeMillis();
        List<String> errors = new ArrayList<>();
        Group g = ScanModel.parse(req.definition(), errors);
        String universe = UNIVERSES.contains(req.universe()) ? req.universe() : "ALL_CASH";
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("readable", errors.isEmpty() ? ScanModel.describe(g) : null);
        out.put("universe", universe);
        if (!errors.isEmpty()) {
            out.put("errors", errors);
            out.put("rows", List.of());
            return out;
        }

        List<String> syms = req.onlySymbols() != null && !req.onlySymbols().isEmpty()
            ? req.onlySymbols().stream().map(s -> s.trim().toUpperCase(Locale.ROOT)).toList()
            : symbols(universe, req.watchlistId(), userId);
        LocalDate today = DateUtil.todayDate();
        LocalTime now = LocalTime.now(DateUtil.IST);
        boolean sessionDay = isTradingDay(today);
        boolean useLive = req.includeLive() && sessionDay && !now.isBefore(LocalTime.of(9, 15));
        LocalDate from = today.minusDays(HISTORY_CALENDAR_DAYS);

        List<Expr> exprs = ScanModel.expressions(g);
        List<Map<String, Object>> columns = new ArrayList<>();
        for (Expr e : exprs) {
            Map<String, Object> col = new LinkedHashMap<>();
            col.put("key", colKey(e));
            col.put("label", ScanModel.label(e, false));
            columns.add(col);
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        int evaluated = 0, noData = 0, unknown = 0, liveUsed = 0;
        List<String> unknownSample = new ArrayList<>();
        LocalDate asOf = null;
        Map<LocalDate, Integer> bars = new HashMap<>();
        for (int i = 0; i < syms.size(); i += CHUNK) {
            List<String> chunk = syms.subList(i, Math.min(syms.size(), i + CHUNK));
            Map<String, Candles> data = loadDaily(chunk, from);
            Map<String, double[]> live = useLive ? liveBars(chunk, today) : Map.of();
            for (String s : chunk) {
                Candles c = data.get(s);
                if (c == null || c.size() == 0) { noData++; continue; }
                double[] lb = live.get(s);
                if (lb != null && c.lastDate().isBefore(today)) {
                    c = append(c, today, lb);
                    liveUsed++;
                }
                evaluated++;
                bars.merge(c.lastDate(), 1, Integer::sum);
                if (asOf == null || c.lastDate().isAfter(asOf)) asOf = c.lastDate();
                ScanEngine eng = new ScanEngine(c);
                ScanEngine.Verdict v = eng.evaluate(g);
                if (v == ScanEngine.Verdict.UNKNOWN) {
                    unknown++;
                    if (unknownSample.size() < 20) unknownSample.add(s);
                    continue;
                }
                if (v != ScanEngine.Verdict.TRUE) continue;
                rows.add(row(s, c, eng, exprs));
            }
        }
        rows.sort(Comparator.comparing((Map<String, Object> r) -> (Double) r.get("change_pct"),
            Comparator.nullsLast(Comparator.reverseOrder())));
        boolean truncated = rows.size() > MAX_ROWS;
        if (truncated) rows = new ArrayList<>(rows.subList(0, MAX_ROWS));

        out.put("columns", columns);
        out.put("rows", rows);
        out.put("matched", rows.size());
        out.put("truncated", truncated);
        out.put("universe_size", syms.size());
        out.put("evaluated", evaluated);
        out.put("no_data", noData);
        out.put("not_enough_history", unknown);
        out.put("not_enough_history_sample", unknownSample);
        out.put("as_of", asOf == null ? null : asOf.toString());
        out.put("as_of_count", asOf == null ? 0 : bars.get(asOf));          // stocks whose last price is of that day
        out.put("live_bars", liveUsed);
        out.put("elapsed_ms", System.currentTimeMillis() - t0);
        if (syms.isEmpty()) out.put("note", emptyUniverseNote(universe));
        return out;
    }

    private static String emptyUniverseNote(String universe) {
        return switch (universe) {
            case "NIFTY_50", "NIFTY_500" -> "The " + (universe.equals("NIFTY_50") ? "Nifty 50" : "Nifty 500")
                + " list is not loaded. Load index membership in Data Management, then scan again.";
            case "FNO" -> "The F&O contract list is empty. Refresh the instrument list on the Broker page.";
            case "WATCHLIST" -> "Choose a watchlist that has stocks in it.";
            default -> "No daily candles are stored yet.";
        };
    }

    private boolean isTradingDay(LocalDate d) {
        try {
            return calendar.isTradingDay(d);
        } catch (Exception e) {
            return d.getDayOfWeek().getValue() < 6;
        }
    }

    static String colKey(Expr e) {
        return (e.seriesKey() + "@" + e.offset()).replaceAll("[^A-Za-z0-9@:._-]", "_");
    }

    private static Map<String, Object> row(String sym, Candles c, ScanEngine eng, List<Expr> exprs) {
        int n = c.size();
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("symbol", sym);
        r.put("date", c.lastDate().toString());
        r.put("close", c.close[n - 1]);
        r.put("change_pct", n >= 2 && c.close[n - 2] > 0 ? round((c.close[n - 1] / c.close[n - 2] - 1) * 100, 2) : null);
        r.put("volume", (long) c.volume[n - 1]);
        Map<String, Object> vals = new LinkedHashMap<>();
        for (Expr e : exprs) {
            double v = eng.shownValue(e);
            vals.put(colKey(e), Double.isNaN(v) ? null : round(v, 4));
        }
        r.put("values", vals);
        return r;
    }

    private static double round(double v, int dp) {
        double f = Math.pow(10, dp);
        return Math.round(v * f) / f;
    }

    // ── Saved strategies ─────────────────────────────────────────────────────

    public List<Map<String, Object>> list(long userId) {
        return jdbc.queryForList(
            "SELECT s.id, name, description, universe, watchlist_id, readable, last_run_at, last_match_count, "
          + "created_at, updated_at, track_daily, to_char(r.run_date,'DD-Mon-YYYY') AS tracked_on, r.status AS tracked_status, "
          + "r.stored_count AS tracked_count, r.note AS tracked_note FROM scanner_strategies s LEFT JOIN LATERAL "
          + "(SELECT * FROM scanner_tracking_runs t WHERE t.strategy_id = s.id ORDER BY t.run_date DESC LIMIT 1) r ON TRUE "
          + "WHERE user_id = ? AND deleted_at IS NULL ORDER BY updated_at DESC", userId);
    }

    public Map<String, Object> get(long userId, long id) {
        List<Map<String, Object>> r = jdbc.queryForList(
            "SELECT * FROM scanner_strategies WHERE id = ? AND user_id = ? AND deleted_at IS NULL", id, userId);
        if (r.isEmpty()) return null;
        Map<String, Object> m = new LinkedHashMap<>(r.get(0));
        try {
            m.put("definition", mapper.readTree(String.valueOf(m.get("definition"))));
        } catch (Exception e) {
            m.put("definition", null);
        }
        return m;
    }

    /** Insert ({@code id} null) or update; returns the saved row, or the validation errors. */
    public Map<String, Object> save(long userId, long institutionId, Long id, String name, String description,
                                    String universe, Long watchlistId, JsonNode definition) {
        List<String> errors = new ArrayList<>();
        if (name == null || name.isBlank()) errors.add("Give the strategy a name.");
        Group g = ScanModel.parse(definition, errors);
        String u = UNIVERSES.contains(universe) ? universe : "ALL_CASH";
        if ("WATCHLIST".equals(u) && watchlistId == null) errors.add("Choose a watchlist.");
        if (!errors.isEmpty()) return Map.of("errors", errors);
        String json;
        try { json = mapper.writeValueAsString(definition); } catch (Exception e) { return Map.of("errors", List.of("Could not store the conditions.")); }
        String readable = ScanModel.describe(g);
        Timestamp now = Timestamp.valueOf(LocalDateTime.now(DateUtil.IST));
        Long wl = "WATCHLIST".equals(u) ? watchlistId : null;
        if (id == null) {
            id = jdbc.queryForObject(
                "INSERT INTO scanner_strategies(user_id, institution_id, name, description, universe, watchlist_id, "
              + "definition, readable, created_at, updated_at) VALUES (?,?,?,?,?,?,?,?,?,?) RETURNING id",
                Long.class, userId, institutionId, name.trim(), description, u, wl, json, readable, now, now);
        } else {
            int n = jdbc.update(
                "UPDATE scanner_strategies SET name=?, description=?, universe=?, watchlist_id=?, definition=?, "
              + "readable=?, updated_at=? WHERE id=? AND user_id=? AND deleted_at IS NULL",
                name.trim(), description, u, wl, json, readable, now, id, userId);
            if (n == 0) return null;
        }
        return get(userId, id);
    }

    public boolean delete(long userId, long id) {
        // Kept days cannot be removed and need the name; a strategy without any is gone for good.
        return jdbc.update("UPDATE scanner_strategies SET deleted_at = now(), track_daily = FALSE WHERE id = ? AND user_id = ? AND deleted_at IS NULL "
                + "AND EXISTS (SELECT 1 FROM qualified_stocks q WHERE q.source_type = 'USER_LOGIC' AND q.logic_id = scanner_strategies.id)", id, userId) > 0
            || jdbc.update("DELETE FROM scanner_strategies WHERE id = ? AND user_id = ? AND deleted_at IS NULL", id, userId) > 0;
    }

    /** How many strategies one person may have kept daily: each is a scan of the whole market at 3:15 PM. */
    public static final int MAX_TRACKED = 10;

    /** @return false when there is no such strategy of this person */
    @org.springframework.transaction.annotation.Transactional
    public boolean track(long userId, long id, boolean on) {
        if (on) {
            jdbc.queryForList("SELECT id FROM users WHERE id = ? FOR UPDATE", userId);      // two at once cannot both be the tenth
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM scanner_strategies WHERE user_id = ? AND track_daily AND deleted_at IS NULL AND id <> ?", Integer.class, userId, id);
            if (n != null && n >= MAX_TRACKED)
                throw new com.traderakshak.exception.TradeRakshakException("SCN-010", "You can keep " + MAX_TRACKED + " strategies daily. Switch one off first.");
        }
        return jdbc.update("UPDATE scanner_strategies SET track_daily = ? WHERE id = ? AND user_id = ? AND deleted_at IS NULL", on, id, userId) > 0;
    }

    public Map<String, Object> duplicate(long userId, long id) {
        Map<String, Object> src = get(userId, id);
        if (src == null) return null;
        String base = String.valueOf(src.get("name")) + " (copy)";
        Timestamp now = Timestamp.valueOf(LocalDateTime.now(DateUtil.IST));
        Long newId = jdbc.queryForObject(
            "INSERT INTO scanner_strategies(user_id, institution_id, name, description, universe, watchlist_id, "
          + "definition, readable, created_at, updated_at) "
          + "SELECT user_id, institution_id, ?, description, universe, watchlist_id, definition, readable, ?, ? "
          + "FROM scanner_strategies WHERE id = ? AND user_id = ? RETURNING id",
            Long.class, base, now, now, id, userId);
        return get(userId, newId);
    }

    public void recordRun(long userId, long id, int matched) {
        jdbc.update("UPDATE scanner_strategies SET last_run_at = ?, last_match_count = ? WHERE id = ? AND user_id = ?",
            Timestamp.valueOf(LocalDateTime.now(DateUtil.IST)), matched, id, userId);
    }
}
