package com.traderakshak.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Fetches and stores a numeric market capitalisation per symbol.
 *
 * <h2>Why this exists</h2>
 *
 * <p>Nothing in the system held one. {@code stock_master.market_cap} was present but empty on
 * every one of its 23,866 rows, {@code stock_snapshot} and {@code fundamentals} were empty
 * tables, and no broker or exchange fetcher referenced market cap at all. The only market cap
 * anywhere was {@code tracked_stocks.market_cap_name} - a text band (Largecap / Midcap /
 * Smallcap) that arrives in the user's own uploaded file. A rule like "market cap at or above
 * 1000 crore" therefore could not be evaluated, because there was no number to compare.
 *
 * <h2>How the figure is derived</h2>
 *
 * <p>Market cap is {@code issued size x last price}. NSE publishes issued size (shares
 * outstanding) on its quote endpoint; the price is the same figure the rest of the application
 * already uses. Issued size changes rarely - a split, a buyback, an allotment - so this is a
 * periodic refresh, not something to call per screen load.
 *
 * <h2>What it refuses to do</h2>
 *
 * <p>A symbol whose response cannot be parsed, or whose issued size or price is missing or zero,
 * is left untouched and counted as a failure. It is never written as zero: a zero market cap
 * would pass a "below X" filter and fail an "above X" one, silently changing which stocks a
 * strategy selects. An absent value is visible; a wrong one is not.
 *
 * <p>Fields are located by name anywhere in the response rather than by a fixed path, so a
 * change in how NSE nests its JSON degrades into "not found" for that symbol rather than a
 * parse failure for the whole run.
 */
@Service
public class MarketCapFetchService {

    private static final Logger log = LoggerFactory.getLogger(MarketCapFetchService.class);

    private static final String QUOTE_URL = "https://www.nseindia.com/api/quote-equity?symbol=";

    /** Courtesy pause between symbol requests. NSE throttles, and a burst gets the client blocked. */
    private static final long PAUSE_MS = 350L;

    private final EntityManager em;
    private final NseExchangeFetchService nse;
    private final ObjectMapper mapper = new ObjectMapper();

    public MarketCapFetchService(EntityManager em, NseExchangeFetchService nse) {
        this.em = em;
        this.nse = nse;
    }

    /** One symbol's outcome, so a run can report what happened rather than just a total. */
    public record Result(String symbol, Double marketCap, Double issuedSize, Double price,
                         String error) {}

    /**
     * Refresh market cap for the given symbols, or for the Nifty 500 when none are given.
     *
     * @param limit stop after this many symbols; 0 means all. A first run against a few symbols
     *              is how to confirm the endpoint still answers before spending 500 requests.
     */
    public Map<String, Object> refresh(List<String> symbols, int limit) {
        List<String> targets = (symbols == null || symbols.isEmpty()) ? nifty500() : symbols;
        if (targets.isEmpty()) {
            return Map.of("success", false, "updated", 0, "failed", 0,
                "message", "No symbols to refresh. Nifty 500 membership is empty, so pass symbols "
                         + "explicitly or populate stock_index_membership for NIFTY_500.");
        }
        if (limit > 0 && targets.size() > limit) targets = targets.subList(0, limit);

        List<Result> ok = new ArrayList<>(), failed = new ArrayList<>();
        for (String sym : targets) {
            Result r = fetchOne(sym);
            if (r.marketCap() != null && r.marketCap() > 0) {
                try {
                    store(r);
                    ok.add(r);
                } catch (Exception e) {
                    failed.add(new Result(sym, null, null, null, "store failed: " + e.getMessage()));
                }
            } else {
                failed.add(r);
            }
            try { Thread.sleep(PAUSE_MS); } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", !ok.isEmpty());
        out.put("requested", targets.size());
        out.put("updated", ok.size());
        out.put("failed", failed.size());
        // The first few failures by name and reason. A run that updates nothing should say why
        // on its own, rather than needing the server log to be read.
        out.put("failures", failed.stream().limit(10)
            .map(f -> Map.of("symbol", f.symbol(), "reason", String.valueOf(f.error()))).toList());
        out.put("sample", ok.stream().limit(5)
            .map(r -> Map.of("symbol", r.symbol(), "issued_size", r.issuedSize(),
                             "price", r.price(), "market_cap", r.marketCap())).toList());
        if (ok.isEmpty()) {
            out.put("message", "No symbol could be priced. If every failure reads HTTP 401/403, "
                + "NSE is refusing this host - the same handshake the index-constituent fetch "
                + "uses is already applied, so that is a network or blocking issue, not a "
                + "parsing one.");
        }
        return out;
    }

    private Result fetchOne(String symbol) {
        String sym = symbol == null ? "" : symbol.trim().toUpperCase(Locale.ROOT);
        if (sym.isEmpty()) return new Result(symbol, null, null, null, "blank symbol");
        try {
            String url = QUOTE_URL + URLEncoder.encode(sym, StandardCharsets.UTF_8);
            String body = nse.fetchNseApiJson(url);
            if (body == null || body.isBlank()) return new Result(sym, null, null, null, "empty response");

            JsonNode root = mapper.readTree(body);
            Double issued = findNumber(root, "issuedSize");
            Double price = findNumber(root, "lastPrice");
            if (price == null || price <= 0) price = findNumber(root, "closePrice");
            if (issued == null || issued <= 0) return new Result(sym, null, issued, price, "issuedSize missing");
            if (price == null || price <= 0)   return new Result(sym, null, issued, price, "price missing");

            double cap = issued * price;
            return new Result(sym, cap, issued, price, null);
        } catch (Exception e) {
            return new Result(sym, null, null, null, e.getMessage());
        }
    }

    /**
     * Depth-first search for a numeric field by name.
     *
     * <p>Deliberately not a fixed path like {@code securityInfo.issuedSize}: the response shape
     * is outside our control, and a rename one level up should cost one symbol, not the run.
     * NSE also quotes some numbers as strings with separators, so those are parsed too.
     */
    static Double findNumber(JsonNode node, String field) {
        if (node == null) return null;
        if (node.isObject()) {
            JsonNode direct = node.get(field);
            if (direct != null) {
                Double v = asNumber(direct);
                if (v != null) return v;
            }
            Iterator<String> names = node.fieldNames();
            while (names.hasNext()) {
                Double v = findNumber(node.get(names.next()), field);
                if (v != null) return v;
            }
        } else if (node.isArray()) {
            for (JsonNode child : node) {
                Double v = findNumber(child, field);
                if (v != null) return v;
            }
        }
        return null;
    }

    private static Double asNumber(JsonNode n) {
        if (n == null || n.isNull()) return null;
        if (n.isNumber()) return n.asDouble();
        if (n.isTextual()) {
            String t = n.asText().replace(",", "").trim();
            if (t.isEmpty() || t.equals("-")) return null;
            try { return Double.parseDouble(t); } catch (NumberFormatException e) { return null; }
        }
        return null;
    }

    /**
     * Writes the figure onto the existing column.
     *
     * <p>Its own transaction, so one symbol's write cannot roll back a run of hundreds.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    protected void store(Result r) {
        em.createNativeQuery(
            "UPDATE stock_master SET market_cap = ? "
          + "WHERE UPPER(TRIM(symbol)) = ?")
            .setParameter(1, r.marketCap())
            .setParameter(2, r.symbol())
            .executeUpdate();
    }

    @SuppressWarnings("unchecked")
    private List<String> nifty500() {
        try {
            return em.createNativeQuery(
                "SELECT DISTINCT UPPER(TRIM(symbol)) FROM stock_index_membership "
              + "WHERE index_key = 'NIFTY_500' AND COALESCE(is_active,1) = 1 "
              + "AND COALESCE(symbol,'') <> ''").getResultList();
        } catch (Exception e) {
            log.debug("[MarketCap] membership unavailable: {}", e.getMessage());
            return List.of();
        }
    }
}
