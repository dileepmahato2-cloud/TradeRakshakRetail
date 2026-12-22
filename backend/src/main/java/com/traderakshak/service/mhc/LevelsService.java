package com.traderakshak.service.mhc;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.*;

/**
 * Support and resistance for every visible NSE index, from index_data's daily bars (Prompt 4, Part B).
 *
 * <ul>
 *   <li>Days without a high or a low are skipped; such an index simply has fewer bars.</li>
 *   <li>Fewer than 60 bars: no levels. 60-249 bars: the pooled hold rates of all NSE indices.
 *       250 bars or more: the index's own rates, with the pool for buckets it has tested under 30 times.</li>
 *   <li>The pool is every NSE index's own replay added together, whatever its length.</li>
 *   <li>Calibration is redone once a calendar month (version = yyyy-MM of the last bar), and whenever history
 *       was loaded or a person asked: a table kept from before a backfill knows nothing of the days it added.</li>
 *   <li>Only levels whose bucket held at least 70% in at least 30 tests are stored. When none does, the
 *       nearest measured ones are given with status BELOW_STANDARD and their real rate, never as if they passed.
 *       (15 months of real NSE closes, Sep 2025 - Dec 2026: the best bucket held 64.8%, so this is the usual case.)</li>
 * </ul>
 */
@Slf4j
@Service
public class LevelsService {

    public static final String POOL = "NSE_INDEX";
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public LevelsService(JdbcTemplate jdbc, PlatformTransactionManager tm) { this.jdbc = jdbc; this.tx = new TransactionTemplate(tm); }

    /** Daily bars with a usable high and low, oldest first. */
    public List<LevelsEngine.Bar> bars(String code) {
        return jdbc.query("SELECT trade_date, open, high, low, close FROM index_data WHERE symbol=? AND high>0 AND low>0 AND close>0 "
                + "AND high>=low ORDER BY trade_date",
            (rs, i) -> new LevelsEngine.Bar(LocalDate.parse(rs.getString(1)), rs.getDouble(2) > 0 ? rs.getDouble(2) : rs.getDouble(5),
                rs.getDouble(3), rs.getDouble(4), rs.getDouble(5)), code);
    }

    /** Recomputes every visible NSE index with the month's calibration. Returns {indices, with_levels}. */
    public Map<String, Object> runAll() { return runAll(false); }

    /** @param recalibrate replay the stored history again instead of using the month's saved hold rates. */
    public Map<String, Object> runAll(boolean recalibrate) {
        List<String> codes = jdbc.queryForList("SELECT code FROM index_registry WHERE grp='NSE' AND active AND NOT hidden ORDER BY code", String.class);
        Map<String, List<LevelsEngine.Bar>> all = new LinkedHashMap<>();
        for (String c : codes) all.put(c, bars(c));
        String version = all.values().stream().filter(b -> !b.isEmpty()).map(b -> b.get(b.size() - 1).date())
            .max(Comparator.naturalOrder()).map(LevelsService::version).orElse(null);
        if (version == null) return Map.of("indices", codes.size(), "with_levels", 0);
        // Every index is replayed for the pool; only one with a full year is judged by its own tally.
        LevelsEngine.Tally pool = recalibrate ? null : loadTally(version, POOL);
        boolean poolFresh = pool == null;
        if (poolFresh) pool = new LevelsEngine.Tally();
        Map<String, LevelsEngine.Tally> own = new HashMap<>();
        for (var e : all.entrySet()) {
            boolean full = e.getValue().size() >= LevelsEngine.FULL_BARS;
            if (e.getValue().size() < LevelsEngine.MIN_BARS || (!full && !poolFresh)) continue;
            LevelsEngine.Tally t = poolFresh ? null : loadTally(version, e.getKey());
            if (t == null) {
                t = LevelsEngine.calibrate(e.getValue());
                if (full) saveTally(version, e.getKey(), t);
            }
            if (full) own.put(e.getKey(), t);
            if (poolFresh) pool.addAll(t);
        }
        if (poolFresh) saveTally(version, POOL, pool);
        int with = 0;
        for (var e : all.entrySet()) {
            List<LevelsEngine.Bar> b = e.getValue();
            if (b.size() < LevelsEngine.MIN_BARS) { clear(e.getKey()); continue; }
            if (store(e.getKey(), b, own.get(e.getKey()), pool, version) > 0) with++;
        }
        return Map.of("indices", codes.size(), "with_levels", with, "calibration_version", version);
    }

    static String version(LocalDate day) { return day.toString().substring(0, 7); }

    int store(String code, List<LevelsEngine.Bar> b, LevelsEngine.Tally own, LevelsEngine.Tally pool, String version) {
        int end = b.size() - 1;
        Double atr = LevelsEngine.atr(b)[end];
        if (atr == null || atr <= 0) return 0;
        double close = b.get(end).close();
        var shown = LevelsEngine.select(LevelsEngine.candidates(b, end, atr), own, pool, close, atr);
        LocalDate day = b.get(end).date();
        return tx.execute(s -> {
            jdbc.update("DELETE FROM sr_levels WHERE instrument=? AND trade_date=?", code, day);
            int n = 0;
            for (int side = 0; side < 2; side++) {
                int rank = 1;
                for (var x : shown.get(side)) {
                    jdbc.update("INSERT INTO sr_levels(instrument,trade_date,side,rank,price,kind,touches,hold_rate,tests,scope,calibration_version,close,atr) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)", code, day, x.level().side(), rank++, x.level().price(), x.level().kind(),
                        x.level().touches(), x.holdRate(), x.tests(), x.scope(), version, close, atr);
                    n++;
                }
            }
            // A row-less day still needs its close and ATR on screen: keep them in the levels reply instead.
            return n;
        });
    }

    private void clear(String code) { jdbc.update("DELETE FROM sr_levels WHERE instrument=?", code); }

    LevelsEngine.Tally loadTally(String version, String scope) {
        LevelsEngine.Tally t = new LevelsEngine.Tally();
        jdbc.query("SELECT side, bucket, tests, holds FROM sr_calibration WHERE version=? AND scope=?", rs -> {
            t.counts.put(rs.getString(1) + "|" + rs.getString(2), new int[]{rs.getInt(3), rs.getInt(4)});
        }, version, scope);
        return t.counts.isEmpty() ? null : t;
    }

    void saveTally(String version, String scope, LevelsEngine.Tally t) {
        tx.executeWithoutResult(s -> {
            jdbc.update("DELETE FROM sr_calibration WHERE version=? AND scope=?", version, scope);
            List<Object[]> rows = new ArrayList<>();
            t.counts.forEach((k, v) -> {
                int bar = k.indexOf('|');
                rows.add(new Object[]{version, scope, k.substring(bar + 1), k.substring(0, bar), v[0], v[1]});
            });
            jdbc.batchUpdate("INSERT INTO sr_calibration(version,scope,bucket,side,tests,holds) VALUES (?,?,?,?,?,?)", rows);
        });
    }

    /** The reply of GET /v1/levels/{code}. Prices are rounded to the tick (0.05); rates to 2 decimals. */
    public Map<String, Object> levels(String code) { return levels(code, null); }

    /** As {@link #levels(String)}, as of the last bar on or before {@code cut} (null: the latest). Institute logins read a delayed day. */
    public Map<String, Object> levels(String code, LocalDate cut) {
        List<Map<String, Object>> inst = jdbc.queryForList("SELECT code, display_name AS name, grp AS \"group\", currency, category, hidden FROM index_registry WHERE code=?", code);
        if (inst.isEmpty()) return null;
        List<LevelsEngine.Bar> b = bars(code);
        if (cut != null) b = b.stream().filter(x -> !x.date().isAfter(cut)).toList();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("instrument", inst.get(0));
        out.put("bars", b.size());
        if (b.isEmpty()) { out.put("status", "NO_DATA"); out.put("message", "No daily bars with a high and a low are stored for this index."); return out; }
        int end = b.size() - 1;
        out.put("asOf", b.get(end).date().toString());
        out.put("close", b.get(end).close());
        Double atr = LevelsEngine.atr(b)[end];
        out.put("atr", atr == null ? null : round(atr, 2));
        if (b.size() < LevelsEngine.MIN_BARS) {
            out.put("status", "TOO_FEW_BARS");
            out.put("message", "Only " + b.size() + " trading days are stored; levels need at least " + LevelsEngine.MIN_BARS + ".");
            out.put("support", List.of()); out.put("resistance", List.of());
            return out;
        }
        out.put("status", "OK");
        out.put("pooled", b.size() < LevelsEngine.FULL_BARS);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT side, rank, price, kind, touches, hold_rate, tests, scope, calibration_version "
            + "FROM sr_levels WHERE instrument=? AND trade_date=? ORDER BY side, rank", code, b.get(end).date());
        List<Map<String, Object>> sup = new ArrayList<>(), res = new ArrayList<>();
        String ver = null;
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = shown(r.get("rank"), ((Number) r.get("price")).doubleValue(), b.get(end).close(), ((Number) r.get("hold_rate")).doubleValue(),
                r.get("tests"), r.get("kind"), r.get("touches"), r.get("scope"));
            ver = (String) r.get("calibration_version");
            ("SUPPORT".equals(r.get("side")) ? sup : res).add(m);
        }
        if (rows.isEmpty()) {
            // No rows has three meanings, and saying "not worked out" for all of them hid the real one.
            out.put("support", List.of()); out.put("resistance", List.of());
            // The newest calibration up to that month: early in a month its own is not made yet.
            String v = jdbc.queryForObject("SELECT max(version) FROM sr_calibration WHERE scope=? AND version<=?", String.class, POOL, version(b.get(end).date()));
            if (v == null) {
                // An empty replay is never saved, so no calibration can also mean that no level has been tested yet.
                boolean tooLittle = LevelsEngine.calibrate(b).counts.isEmpty();
                out.put("status", tooLittle ? "TOO_LITTLE_HISTORY" : "NOT_STORED");
                out.put("message", tooLittle ? tooLittle(b.size())
                    : "Levels for " + b.get(end).date() + " have not been worked out yet. The closes are stored; the calculation runs each weekday evening after 20:50 IST.");
                return out;
            }
            var near = atr == null || atr <= 0 ? List.<List<LevelsEngine.Shown>>of(List.of(), List.of())
                : LevelsEngine.nearest(LevelsEngine.candidates(b, end, atr), b.size() < LevelsEngine.FULL_BARS ? null : loadTally(v, code), loadTally(v, POOL), b.get(end).close(), atr);
            if (near.get(0).isEmpty() && near.get(1).isEmpty()) {
                out.put("status", "TOO_LITTLE_HISTORY");
                out.put("message", tooLittle(b.size()));
                return out;
            }
            out.put("status", "BELOW_STANDARD");
            out.put("calibrationVersion", v);
            out.put("message", "No level reaches the 70% standard right now. These are the nearest ones, with how often similar levels held in the past. Treat them as weak.");
            for (int side = 0; side < 2; side++) {
                List<Map<String, Object>> list = new ArrayList<>();
                for (var x : near.get(side))
                    list.add(shown(list.size() + 1, x.level().price(), b.get(end).close(), x.holdRate(), x.tests(), x.level().kind(), x.level().touches(), x.scope()));
                out.put(side == 0 ? "support" : "resistance", list);
            }
            return out;
        }
        out.put("calibrationVersion", ver);
        out.put("support", sup);
        out.put("resistance", res);
        Map<String, Object> notes = new LinkedHashMap<>();
        if (sup.size() < 2) notes.put("supportShortfall", sup.isEmpty() ? "No support clears 70% right now." : "Only one support clears 70% right now.");
        if (res.size() < 2) notes.put("resistanceShortfall", res.isEmpty() ? "No resistance clears 70% right now." : "Only one resistance clears 70% right now.");
        out.put("notes", notes);
        return out;
    }

    private static String tooLittle(int days) {
        return days + " trading days are stored, too few to measure how often a level holds. Load about 15 months of index closes ("
            + LevelsEngine.FULL_BARS + " trading days or more).";
    }

    private static Map<String, Object> shown(Object rank, double price, double close, double rate, Object tests, Object kind, Object touches, Object scope) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rank", rank);
        m.put("price", round(Math.round(price / 0.05) * 0.05, 2));
        m.put("distancePct", round(LevelsEngine.distancePct(price, close), 2));
        m.put("holdRate", round(rate, 2));
        m.put("tests", tests);
        m.put("kind", kind);
        m.put("touches", touches);
        m.put("scope", scope);
        return m;
    }

    static double round(double v, int dp) { return java.math.BigDecimal.valueOf(v).setScale(dp, java.math.RoundingMode.HALF_UP).doubleValue(); }
}
