package com.traderakshak.service.fnobt;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Which timeframes can actually be studied, measured rather than declared.
 *
 * <p>The brief asks for eight candle widths and for only those with history to be selectable.
 * {@code broker_market_candles} stores two {@code candle_mode} values - DAILY, and INTRADAY which is
 * hourly, seven bars a session from 09:15 to 15:15. There is no 1, 3, 5, 10, 15 or 30-minute data,
 * and none can be derived: a finer bar cannot be cut out of a coarser one. Those six are reported as
 * unavailable with the reason, so the screen can show them disabled instead of pretending.
 *
 * <p>Hourly carries a further trap. Its history is in two disjoint stretches with about a year
 * missing between them, so a range spanning the gap would join one stretch to the other and compute
 * an indicator across fourteen months of nothing. {@link #gaps} reports the stretches, and
 * {@link #rangeFault} refuses a range that straddles a gap rather than quietly returning a number.
 */
@Service
public class FnoBtCoverageService {

    /** A gap of more than this many calendar days inside a timeframe splits its history in two. */
    static final int GAP_DAYS = 20;

    @PersistenceContext
    private EntityManager em;

    /** A timeframe the screen may offer, and what stands behind it. */
    public record Timeframe(String key, String label, boolean available, String reason,
                            LocalDate firstDate, LocalDate lastDate, int sessions, int minBars,
                            List<Stretch> stretches) {}

    /** One unbroken run of sessions. */
    public record Stretch(LocalDate from, LocalDate to, int sessions) {}

    /**
     * The eight widths of the brief, in its order. Minimum bars come from the live module's own
     * figures - 150 hourly, 100 daily - which allow for Wilder's RSI remembering its seed rather
     * than only the formula's own look-back.
     */
    public List<Timeframe> timeframes() {
        List<Timeframe> out = new ArrayList<>();
        for (String[] spec : new String[][] {
                { "1",     "1 minute",   "" }, { "3",  "3 minutes",  "" },
                { "5",     "5 minutes",  "" }, { "10", "10 minutes", "" },
                { "15",    "15 minutes", "" }, { "30", "30 minutes", "" },
                { "60",    "1 hour",     "INTRADAY" },
                { "DAILY", "Daily",      "DAILY" } }) {
            String key = spec[0], label = spec[1], mode = spec[2];
            if (mode.isEmpty()) {
                out.add(new Timeframe(key, label, false,
                    "No " + label.toLowerCase() + " candles are stored, and a finer candle cannot be "
                  + "derived from a wider one.", null, null, 0, 0, List.of()));
                continue;
            }
            List<LocalDate> days = sessionDates(mode);
            int minBars = "DAILY".equals(key) ? 100 : 150;
            if (days.isEmpty()) {
                out.add(new Timeframe(key, label, false, "No stored candles.", null, null, 0, minBars, List.of()));
                continue;
            }
            List<Stretch> stretches = stretches(days);
            out.add(new Timeframe(key, label, true, null, days.get(0), days.get(days.size() - 1),
                days.size(), minBars, stretches));
        }
        return out;
    }

    /** Every session that has at least one candle of this mode, oldest first. */
    @SuppressWarnings("unchecked")
    List<LocalDate> sessionDates(String mode) {
        List<Object> rows = em.createNativeQuery(
            "SELECT DISTINCT trade_date FROM broker_market_candles "
          + "WHERE UPPER(COALESCE(candle_mode,'')) = :mode AND trade_date IS NOT NULL "
          + "ORDER BY trade_date")
            .setParameter("mode", mode).getResultList();
        List<LocalDate> out = new ArrayList<>();
        for (Object r : rows) {
            LocalDate d = toDate(r);
            if (d != null) out.add(d);
        }
        return out;
    }

    /** Splits a session list wherever more than {@value #GAP_DAYS} calendar days pass with nothing. */
    static List<Stretch> stretches(List<LocalDate> days) {
        List<Stretch> out = new ArrayList<>();
        if (days.isEmpty()) return out;
        LocalDate start = days.get(0), prev = days.get(0);
        int n = 1;
        for (int i = 1; i < days.size(); i++) {
            LocalDate d = days.get(i);
            if (prev.plusDays(GAP_DAYS).isBefore(d)) {
                out.add(new Stretch(start, prev, n));
                start = d; n = 0;
            }
            prev = d; n++;
        }
        out.add(new Stretch(start, prev, n));
        return out;
    }

    /**
     * Why this range cannot be studied on this timeframe, or null when it can. Checked before any
     * work starts, because every one of these produces a plausible-looking number if ignored.
     */
    public String rangeFault(String timeframeKey, LocalDate from, LocalDate to) {
        if (from == null || to == null) return "Choose a from and a to date.";
        if (!from.isBefore(to)) return "The from date must come before the to date.";
        Timeframe tf = timeframes().stream().filter(t -> t.key().equals(timeframeKey)).findFirst().orElse(null);
        if (tf == null) return "Unknown timeframe.";
        if (!tf.available()) return tf.reason();
        if (to.isBefore(tf.firstDate()) || from.isAfter(tf.lastDate()))
            return "No " + tf.label().toLowerCase() + " candles in that range. Stored history runs "
                 + tf.firstDate() + " to " + tf.lastDate() + ".";
        List<Stretch> covering = tf.stretches().stream()
            .filter(s -> !s.to().isBefore(from) && !s.from().isAfter(to)).toList();
        if (covering.isEmpty())
            return "The range falls inside a gap in " + tf.label().toLowerCase() + " history.";
        if (covering.size() > 1) {
            StringBuilder sb = new StringBuilder("The range spans a gap in " + tf.label().toLowerCase()
                + " history, so an indicator would be computed across the missing months. Intact stretches: ");
            for (int i = 0; i < covering.size(); i++) {
                Stretch s = covering.get(i);
                sb.append(i > 0 ? ", " : "").append(s.from()).append(" to ").append(s.to());
            }
            return sb.append(". Choose a range inside one of them.").toString();
        }
        return null;
    }

    /** Sessions of this timeframe inside the range, which is what a progress total is built from. */
    public int sessionsInRange(String timeframeKey, LocalDate from, LocalDate to) {
        String mode = "DAILY".equals(timeframeKey) ? "DAILY" : "INTRADAY";
        return (int) sessionDates(mode).stream()
            .filter(d -> !d.isBefore(from) && !d.isAfter(to)).count();
    }

    /** The coverage figures the screen shows beside each timeframe. */
    public Map<String, Object> summary() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("timeframes", timeframes().stream().map(t -> {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("key", t.key());
            e.put("label", t.label());
            e.put("available", t.available());
            e.put("reason", t.reason());
            e.put("firstDate", t.firstDate() == null ? null : t.firstDate().toString());
            e.put("lastDate", t.lastDate() == null ? null : t.lastDate().toString());
            e.put("sessions", t.sessions());
            e.put("minBars", t.minBars());
            e.put("stretches", t.stretches().stream().map(s -> Map.of(
                "from", s.from().toString(), "to", s.to().toString(), "sessions", s.sessions())).toList());
            return e;
        }).toList());
        return m;
    }

    static LocalDate toDate(Object v) {
        if (v == null) return null;
        if (v instanceof java.sql.Date d) return d.toLocalDate();
        if (v instanceof LocalDate d) return d;
        if (v instanceof java.time.LocalDateTime dt) return dt.toLocalDate();
        String s = String.valueOf(v);
        if (s.length() >= 10) {
            try { return LocalDate.parse(s.substring(0, 10)); } catch (RuntimeException ignored) { }
        }
        return null;
    }
}
