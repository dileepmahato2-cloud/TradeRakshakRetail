package com.traderakshak.service;

import com.traderakshak.entity.User;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Search Stock on Stock Upload &amp; Performance Tracker: one symbol's figures from the screens that already
 * compute them. Nothing here is a new calculation.
 * <ul>
 *   <li>Company name, sector, Health: the stock's row of the Nifty 500 scan Market Intelligence uses
 *       ({@link SectorOpportunityService#scan()}, {@code stock_health_score}). Name and sector fall back to the
 *       login's uploaded row, then the instrument list, for a stock outside the Nifty 500.</li>
 *   <li>Phase: Market Intelligence keeps a phase per sector only, so this is the phase of the stock's sector.</li>
 *   <li>Type, Stoch RSI %K / %D, Status: Eligible Stocks 0-5% ({@link EligibleStockQualificationService}).</li>
 *   <li>Health score (Market Health): {@link MarketRegimeService#marketHealth()}, the score only. The status
 *       words of that check are not repeated here.</li>
 * </ul>
 * Missing figures stay null with a reason; none is filled in.
 */
@Service
@RequiredArgsConstructor
public class StockSearchService {

    private static final Pattern SYMBOL = Pattern.compile("[A-Z0-9&_.-]{1,30}");
    /** What may be typed to look a stock up by symbol or company name. No % or _, so nothing typed acts as a LIKE wildcard. */
    private static final Pattern LOOKUP = Pattern.compile("[A-Z0-9&.\\- ]{2,40}");
    /** NSE equity shares in the instrument list (instrument type ES; bonds, ETFs and the like are left out). */
    private static final String NSE_SHARES = "FROM dhan_instruments WHERE UPPER(COALESCE(exchange_segment,'')) = 'NSE_EQ' "
        + "AND UPPER(COALESCE(instrument,'')) = 'EQUITY' AND UPPER(COALESCE(instrument_type,'')) = 'ES' ";
    /** The scan reads every Nifty 500 history (about 2 s); a search reuses it for this long. */
    private static final long SCAN_TTL_MS = 5 * 60_000L;

    private final SectorOpportunityService sectorOpportunity;
    private final EligibleStockQualificationService eligible;
    private final MarketRegimeService marketRegime;
    private final StockTrackerService tracker;
    private final JdbcTemplate jdbc;

    private volatile Map<String, Object> scan;
    private volatile long scanAt;

    private static final Map<String, String> PHASE = Map.of(
        "IMPROVING", "Improving", "LEADING", "Leading", "EARLY_WEAKNESS", "Early weakness",
        "BEARISH_CONFIRMATION", "Bearish", "NEUTRAL", "Neutral", "LAGGING", "Lagging", "WEAKENING", "Weakening");

    public Map<String, Object> search(User user, String raw) {
        String typed = raw == null ? "" : raw.trim().replaceAll("\\s+", " ");
        String key = tracker.normalizeSymbol(typed);
        // Words with a space are a company name ("Tata Motors"), never a symbol run together.
        boolean symbolLike = !typed.contains(" ") && SYMBOL.matcher(key).matches();
        String resolvedFrom = null;
        List<Map<String, Object>> choices = List.of();
        // A company name, or a symbol NSE does not list (PIDILITE for PIDILITIND): look it up in the NSE list.
        if (!symbolLike || !isNseShare(key)) {
            choices = suggest(typed);
            if (choices.size() == 1 || (!choices.isEmpty() && Boolean.TRUE.equals(choices.get(0).get("exact")))) {
                resolvedFrom = typed;
                key = String.valueOf(choices.get(0).get("symbol"));
            } else if (!symbolLike) {
                if (choices.isEmpty())
                    throw new com.traderakshak.exception.TradeRakshakException("TRK-400", "No NSE stock matches \"" + typed + "\". Type a symbol or part of the company name.");
                Map<String, Object> pick = new LinkedHashMap<>();
                pick.put("symbol", typed);
                pick.put("found", false);
                pick.put("suggestions", choices);
                pick.put("disclaimer", "This is not a buy or sell call. It is only for education purpose.");
                return pick;
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("symbol", key);
        if (resolvedFrom != null && !resolvedFrom.equalsIgnoreCase(key)) out.put("resolved_from", resolvedFrom);

        // Market Intelligence scan: name, sector, the stock's health, the sector's phase.
        Map<String, Object> sc = scan();
        Map<String, Object> row = findRow(sc.get("stocks"), "symbol", key);
        String name = row == null ? null : str(row.get("stock_name"));
        String sector = row == null ? null : str(row.get("sector"));
        if (name == null || sector == null) {
            Map<String, Object> mine = uploadedRow(user, key);
            if (name == null) name = str(mine.get("company_name"));
            if (sector == null) sector = str(mine.get("sector"));
        }
        if (name == null) name = instrumentName(key);
        out.put("company_name", name);
        out.put("sector", sector);
        out.put("health", row == null ? null : row.get("stock_health_score"));
        out.put("health_as_of", row == null ? null : row.get("last_updated"));
        out.put("health_note", row != null ? null
            : Boolean.FALSE.equals(sc.get("success")) ? str(sc.get("message"))
            : key + " is not in the Nifty 500 scan Market Intelligence reads, so it has no health reading.");
        Map<String, Object> sec = sector == null ? null : findRow(sc.get("sectors"), "sector", sector);
        String trend = sec == null ? null : str(sec.get("sector_trend"));
        out.put("phase", trend == null ? null : PHASE.getOrDefault(trend, trend.replace('_', ' ').toLowerCase(Locale.ROOT)));
        out.put("phase_note", trend != null ? "Phase of the " + sector + " sector (Market Intelligence keeps phase per sector)."
            : sector == null ? "No sector is known for " + key + "." : "The " + sector + " sector is not in the Market Intelligence scan.");

        // Eligible Stocks 0-5%: type, status, Stoch RSI.
        out.put("type", eligible.isFno(key) ? "F&O Stock" : "Equity Stock");
        Map<String, Object> check = eligible.check(user.getId(), user.getInstitutionId(), key, null);
        List<?> rules = check.get("rules") instanceof List<?> l ? l : List.of();
        boolean qualified = Boolean.TRUE.equals(check.get("eligible"));
        out.put("status", qualified ? "QUALIFIED" : rules.isEmpty() ? "NOT_TESTED" : "NOT_QUALIFIED");
        out.put("status_note", str(check.get("message")));
        out.put("status_date", check.get("qualification_date"));
        out.put("rules", rules);
        Object k = check.get("stoch_k"), d = check.get("stoch_d");
        if (k != null && d != null) {
            out.put("stoch_k", k); out.put("stoch_d", d);
            out.put("stoch_as_of", check.get("qualification_date"));
        } else {
            Map<String, Object> st = eligible.stochOnStoredCloses(key);
            out.put("stoch_k", st.get("stoch_k")); out.put("stoch_d", st.get("stoch_d"));
            out.put("stoch_as_of", st.get("as_of"));
            if (st.isEmpty()) out.put("stoch_note", "No daily closes of " + key + " are stored.");
            else if (st.get("stoch_k") == null) out.put("stoch_note", "Too few stored daily closes to work it out.");
        }

        // Market Health: the market-wide score.
        Map<String, Object> mh = marketRegime.marketHealth();
        boolean ok = mh != null && Boolean.TRUE.equals(mh.get("success"));
        out.put("market_health_score", ok ? mh.get("market_health_score") : null);
        out.put("market_health_as_of", ok ? mh.get("as_of") : null);
        if (!ok) out.put("market_health_note", mh == null ? "Not available." : str(mh.get("message")));

        boolean found = row != null || name != null || !rules.isEmpty() || out.get("stoch_as_of") != null;
        out.put("found", found);
        if (!found) out.put("type", null);   // nothing is known of it, so neither type is claimed
        if (!found && !choices.isEmpty()) out.put("suggestions", choices);
        out.put("disclaimer", "This is not a buy or sell call. It is only for education purpose.");
        return out;
    }

    /**
     * NSE equity shares whose symbol or company name matches what was typed, best first: the exact symbol, symbols
     * that start with it, names that start with it, then names that contain it. At most 10.
     */
    public List<Map<String, Object>> suggest(String raw) {
        String q = raw == null ? "" : raw.trim().replaceAll("\\s+", " ").toUpperCase(Locale.ROOT);
        if (!LOOKUP.matcher(q).matches()) return List.of();
        String compact = q.replace(" ", "");
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT s.symbol, s.name FROM (SELECT UPPER(TRIM(underlying_symbol)) AS symbol, "
          + "MAX(COALESCE(NULLIF(TRIM(display_name),''), NULLIF(TRIM(symbol_name),''))) AS name " + NSE_SHARES
          + "AND underlying_symbol IS NOT NULL GROUP BY 1) s "
          + "WHERE s.symbol LIKE ? OR UPPER(s.name) LIKE ? "
          + "ORDER BY CASE WHEN s.symbol = ? THEN 0 WHEN s.symbol LIKE ? THEN 1 WHEN UPPER(s.name) LIKE ? THEN 2 ELSE 3 END, s.symbol LIMIT 10",
            "%" + compact + "%", "%" + q + "%", compact, compact + "%", q + "%");
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("symbol", r.get("symbol"));
            m.put("name", r.get("name"));
            m.put("exact", compact.equals(r.get("symbol")));
            out.add(m);
        }
        return out;
    }

    private boolean isNseShare(String key) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) " + NSE_SHARES + "AND UPPER(TRIM(underlying_symbol)) = ?", Integer.class, key);
        return n != null && n > 0;
    }

    private Map<String, Object> scan() {
        Map<String, Object> s = scan;
        if (s == null || System.currentTimeMillis() - scanAt > SCAN_TTL_MS) {
            synchronized (this) {
                if (scan == null || System.currentTimeMillis() - scanAt > SCAN_TTL_MS) {
                    scan = sectorOpportunity.scan();
                    scanAt = System.currentTimeMillis();
                }
                s = scan;
            }
        }
        return s;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> findRow(Object list, String field, String value) {
        if (!(list instanceof List<?> l)) return null;
        for (Object o : l)
            if (o instanceof Map<?, ?> m && value.equalsIgnoreCase(String.valueOf(m.get(field)).trim()))
                return (Map<String, Object>) m;
        return null;
    }

    /** The login's own uploaded row of this stock (name and sector as uploaded), if any. */
    private Map<String, Object> uploadedRow(User user, String key) {
        List<Map<String, Object>> r = jdbc.queryForList(
            "SELECT company_name, sector FROM tracked_stocks WHERE user_id = ? AND UPPER(TRIM(symbol)) = ? "
          + "AND COALESCE(is_deleted, 0) = 0 ORDER BY id DESC LIMIT 1", user.getId(), key);
        return r.isEmpty() ? Map.of() : r.get(0);
    }

    /** The NSE (else BSE) equity name from the instrument list. */
    private String instrumentName(String key) {
        List<String> r = jdbc.queryForList(
            "SELECT COALESCE(NULLIF(TRIM(display_name),''), NULLIF(TRIM(symbol_name),'')) FROM dhan_instruments "
          + "WHERE UPPER(TRIM(underlying_symbol)) = ? AND UPPER(COALESCE(exchange_segment,'')) IN ('NSE_EQ','BSE_EQ') "
          + "AND UPPER(COALESCE(instrument,'')) = 'EQUITY' "
          + "ORDER BY CASE WHEN UPPER(exchange_segment) = 'NSE_EQ' THEN 0 ELSE 1 END LIMIT 1", String.class, key);
        return r.isEmpty() ? null : r.get(0);
    }

    private static String str(Object o) {
        if (o == null) return null;
        String s = String.valueOf(o).trim();
        return s.isEmpty() ? null : s;
    }
}
