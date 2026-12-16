package com.traderakshak.broker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.broker.BrokerModels.BrokerAccount;
import com.traderakshak.broker.BrokerModels.BrokerException;
import com.traderakshak.broker.BrokerModels.Candle;
import com.traderakshak.broker.BrokerModels.CandleRequest;
import com.traderakshak.broker.BrokerModels.ConnectionStatus;
import com.traderakshak.broker.BrokerModels.Interval;
import com.traderakshak.broker.BrokerModels.OrderRequest;
import com.traderakshak.broker.BrokerModels.OrderResult;
import com.traderakshak.broker.BrokerModels.Quote;
import com.traderakshak.service.BlockingHttpService;
import com.traderakshak.service.DhanBrokerService;
import com.traderakshak.service.DhanHistoricalBackfillService;
import com.traderakshak.service.DhanLivePriceService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Dhan, behind the abstraction layer. The one broker with real API code today.
 *
 * <p>Nothing here is new behaviour. Order placement moved verbatim from
 * TradingController.submitRealOrder (instrument lookup, order-type mapping, request body, POST);
 * holdings/positions call DhanBrokerService; quotes read the Dhan live feed's latest-quote map;
 * candles go through the backfill engine's own request, throttle and retry. What changed is
 * that callers reach them through an interface, so another broker can stand in its place.
 */
@Component
public class DhanBrokerAdapter implements AuthenticationProvider, OrderExecutionProvider,
        PortfolioProvider, MarketDataProvider, HistoricalDataProvider {

    private static final String DHAN_API = "https://api.dhan.co/v2";
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @PersistenceContext
    private EntityManager em;

    private final BlockingHttpService http;
    private final ObjectMapper mapper;
    private final DhanBrokerService dhanBroker;
    // Providers, not fields: both services are large and start their own sockets and schedules,
    // and the adapter must not be the reason either is constructed early or in a cycle.
    private final ObjectProvider<DhanLivePriceService> liveFeed;
    private final ObjectProvider<DhanHistoricalBackfillService> backfill;

    public DhanBrokerAdapter(BlockingHttpService http, ObjectMapper mapper,
                             DhanBrokerService dhanBroker,
                             ObjectProvider<DhanLivePriceService> liveFeed,
                             ObjectProvider<DhanHistoricalBackfillService> backfill) {
        this.http = http;
        this.mapper = mapper;
        this.dhanBroker = dhanBroker;
        this.liveFeed = liveFeed;
        this.backfill = backfill;
    }

    @Override public String key() { return "dhan"; }

    @Override public String displayName() { return "Dhan"; }

    @Override
    public Set<BrokerCapability> capabilities() {
        return EnumSet.allOf(BrokerCapability.class);
    }

    // ── Authentication ────────────────────────────────────────────────────────

    @Override
    public ConnectionStatus connectionStatus(long userId) {
        try {
            @SuppressWarnings("unchecked")
            List<Object[]> rows = em.createNativeQuery(
                "SELECT token_expiry FROM broker_credentials WHERE user_id=?1 AND broker_name='dhan' "
              + "AND is_active=1 AND is_verified=1 AND access_token_enc IS NOT NULL "
              + "AND access_token_enc<>'' ORDER BY id DESC LIMIT 1")
                .setParameter(1, userId).getResultList();
            if (rows.isEmpty()) {
                return new ConnectionStatus(false, null, "No active, verified Dhan login.");
            }
            String expiry = rows.get(0) == null ? null : String.valueOf(rows.get(0));
            if (expiry != null && !expiry.isBlank() && !"null".equals(expiry)) {
                LocalDateTime exp = LocalDateTime.parse(expiry.length() > 19 ? expiry.substring(0, 19) : expiry);
                if (exp.isBefore(LocalDateTime.now(IST))) {
                    // is_verified stays 1 after the token dies; the expiry is the real answer.
                    return new ConnectionStatus(false, expiry,
                        "Dhan token expired at " + expiry + ". Renew it on the Broker screen.");
                }
            }
            return new ConnectionStatus(true, expiry, "Connected.");
        } catch (Exception e) {
            return new ConnectionStatus(false, null, "Could not read the Dhan login: " + e.getMessage());
        }
    }

    // ── Order execution (moved from TradingController.submitRealOrder) ───────

    /** Backstop for the kill switch: every real order passes here, whichever path sent it. */
    @org.springframework.beans.factory.annotation.Autowired @org.springframework.context.annotation.Lazy
    private com.traderakshak.service.KillSwitchService killSwitch;

    @Override
    public OrderResult placeOrder(BrokerAccount account, OrderRequest req) throws BrokerException {
        var stopped = killSwitch.blockedFor(null, "DHAN", account.credentialId());
        if (stopped.isPresent()) throw new BrokerException("TRADING-KILL-SWITCH", stopped.get());
        Instrument ins = resolveInstrument(req.symbol(), req.securityIdHint(), req.exchangeSegmentHint());
        if (ins == null) {
            throw new BrokerException("TRADING-MAPPING", "Dhan mapping missing for " + req.symbol()
                + ". Refresh Dhan Stock List so underlying_symbol maps to a valid Security ID.");
        }
        Map<String, Object> body = orderBody(account.clientId(), req, ins);
        Map<String, String> headers = Map.of(
            "Accept", "application/json",
            "Content-Type", "application/json",
            "access-token", account.accessToken(),
            "client-id", account.clientId());
        try {
            String response = http.postJson(DHAN_API + "/orders", headers, body, 15000);
            return new OrderResult(mapper.readTree(response), body, ins.toMap());
        } catch (Exception e) {
            throw new BrokerException("TRADING-DHAN", e.getMessage() == null ? "Dhan order failed." : e.getMessage(), e);
        }
    }

    /** The Dhan order body. Static and pure so it can be checked without sending anything. */
    static Map<String, Object> orderBody(String clientId, OrderRequest req, Instrument ins) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("dhanClientId", clientId);
        body.put("correlationId", req.correlationId());
        body.put("transactionType", req.side());
        body.put("exchangeSegment", ins.exchangeSegment());
        body.put("productType", req.productType() == null || req.productType().isBlank() ? "CNC" : req.productType());
        body.put("orderType", BrokerModels.normalizeOrderType(req.orderType()));
        body.put("validity", "DAY");
        body.put("securityId", ins.securityId());
        body.put("quantity", req.quantity());
        body.put("price", req.price());
        body.put("triggerPrice", req.triggerPrice());
        return body;
    }

    // ── Portfolio ────────────────────────────────────────────────────────────

    @Override
    public JsonNode holdings(BrokerAccount a) throws BrokerException {
        try { return dhanBroker.holdings(a.clientId(), a.accessToken()); }
        catch (Exception e) { throw new BrokerException("PORTFOLIO-DHAN", String.valueOf(e.getMessage()), e); }
    }

    @Override
    public JsonNode positions(BrokerAccount a) throws BrokerException {
        try { return dhanBroker.positions(a.clientId(), a.accessToken()); }
        catch (Exception e) { throw new BrokerException("PORTFOLIO-DHAN", String.valueOf(e.getMessage()), e); }
    }

    @Override
    public JsonNode funds(BrokerAccount a) throws BrokerException {
        return get(a, "/fundlimit", "PORTFOLIO-DHAN");
    }

    @Override
    public JsonNode tradeBook(BrokerAccount a) throws BrokerException {
        return get(a, "/trades", "PORTFOLIO-DHAN");
    }

    // ── Order status: Dhan's own field names ARE the canonical shape ────────

    @Override
    public JsonNode orderBook(BrokerAccount a) throws BrokerException {
        return get(a, "/orders", "ORDERS-DHAN");
    }

    @Override
    public JsonNode orderByCorrelation(BrokerAccount a, String correlationId) throws BrokerException {
        try {
            JsonNode n = mapper.readTree(http.get(DHAN_API + "/orders/external/" + correlationId,
                                                  headers(a), 15000));
            return n != null && n.has("orderId") ? n : null;
        } catch (Exception e) {
            // A 404 is the normal answer for an order that never reached Dhan.
            return null;
        }
    }

    private JsonNode get(BrokerAccount a, String path, String code) throws BrokerException {
        try {
            return mapper.readTree(http.get(DHAN_API + path, headers(a), 15000));
        } catch (Exception e) {
            throw new BrokerException(code, String.valueOf(e.getMessage()), e);
        }
    }

    private static Map<String, String> headers(BrokerAccount a) {
        return Map.of("Accept", "application/json", "Content-Type", "application/json",
                      "access-token", a.accessToken(), "client-id", a.clientId());
    }

    // ── Market data: the Dhan feed's latest quote per symbol ─────────────────

    @Override
    public Map<String, Quote> latestQuotes(Collection<String> symbols) {
        Map<String, Quote> out = new HashMap<>();
        DhanLivePriceService feed = liveFeed.getIfAvailable();
        if (feed == null || symbols == null || symbols.isEmpty()) return out;
        Set<String> wanted = new java.util.HashSet<>();
        for (String s : symbols) wanted.add(normalizeSymbol(s));
        for (Map<String, Object> q : feed.latestQuotes()) {
            String sym = normalizeSymbol(str(q.get("symbol")));
            if (!wanted.contains(sym)) continue;
            double ltp = num(q.get("ltp"));
            if (ltp <= 0) continue;                    // absent, never zero
            out.put(sym, new Quote(sym, ltp, num(q.get("open")), num(q.get("high")),
                num(q.get("low")), num(q.get("close")), num(q.get("volume")),
                // The feed stamps each quote as tickReceivedAt; there is no updatedAt key.
                firstNonBlank(str(q.get("updatedAt")), str(q.get("tickReceivedAt")))));
        }
        return out;
    }

    // ── Option chain: POST /v2/optionchain, one underlying per request ───────

    /**
     * Segment codes tried for a stock's option chain, in order. Dhan's documentation shows only
     * the index example (IDX_I) and does not say which code a stock underlying takes, so the
     * first one that returns strikes wins and is recorded on the result.
     */
    static final List<String> STOCK_CHAIN_SEGMENTS = List.of("NSE_FNO", "NSE_EQ");

    /** Dhan allows one option-chain request every 3 seconds; a little over, to stay inside it. */
    private static final long CHAIN_SPACING_MS = 3100;
    private final Object chainPace = new Object();
    private long lastChainCallMs = 0;

    @Override
    public BrokerModels.OptionChain optionChain(BrokerAccount a, String underlyingSymbol,
                                                java.time.LocalDate expiry) throws BrokerException {
        if (a == null) throw new BrokerException("OPTION-CHAIN-LOGIN", "No usable Dhan login (token missing or expired).");
        Instrument ins = resolveInstrument(underlyingSymbol, null, "NSE_EQ");
        if (ins == null) throw new BrokerException("OPTION-CHAIN-MAPPING", "Dhan mapping missing for " + underlyingSymbol + ".");
        String underlyingSecurityId = ins.securityId();
        int scrip;
        try {
            scrip = Integer.parseInt(String.valueOf(underlyingSecurityId).trim());
        } catch (Exception e) {
            throw new BrokerException("OPTION-CHAIN-MAPPING", "Underlying security id '" + underlyingSecurityId + "' is not numeric.");
        }
        String lastError = "no strikes returned";
        for (String seg : STOCK_CHAIN_SEGMENTS) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("UnderlyingScrip", scrip);
            body.put("UnderlyingSeg", seg);
            body.put("Expiry", expiry.toString());
            try {
                pace();
                JsonNode json = mapper.readTree(http.postJson(DHAN_API + "/optionchain", headers(a), body, 15000));
                BrokerModels.OptionChain chain = parseOptionChain(json, underlyingSecurityId, expiry.toString(), seg);
                if (!chain.legs().isEmpty()) return chain;
                lastError = seg + ": " + firstNonBlank(json.path("remarks").toString(), json.path("status").asText(), "no strikes returned");
            } catch (Exception e) {
                lastError = seg + ": " + String.valueOf(e.getMessage());
            }
        }
        throw new BrokerException("OPTION-CHAIN-DHAN", lastError);
    }

    /** POST /v2/optionchain/expirylist: the expiries listed for an underlying now. */
    @Override
    public List<LocalDate> optionExpiries(BrokerAccount a, String underlyingSymbol) throws BrokerException {
        if (a == null) throw new BrokerException("OPTION-CHAIN-LOGIN", "No usable Dhan login (token missing or expired).");
        Instrument ins = resolveInstrument(underlyingSymbol, null, "NSE_EQ");
        if (ins == null) throw new BrokerException("OPTION-CHAIN-MAPPING", "Dhan mapping missing for " + underlyingSymbol + ".");
        String lastError = "no expiries returned";
        for (String seg : STOCK_CHAIN_SEGMENTS) {
            try {
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("UnderlyingScrip", Integer.parseInt(ins.securityId().trim()));
                body.put("UnderlyingSeg", seg);
                pace();
                List<LocalDate> out = parseExpiries(mapper.readTree(http.postJson(DHAN_API + "/optionchain/expirylist", headers(a), body, 15000)));
                if (!out.isEmpty()) return out;
            } catch (Exception e) {
                lastError = seg + ": " + e.getMessage();
            }
        }
        throw new BrokerException("OPTION-EXPIRIES-DHAN", lastError);
    }

    static List<LocalDate> parseExpiries(JsonNode json) {
        java.util.TreeSet<LocalDate> out = new java.util.TreeSet<>();
        JsonNode data = json == null ? null : json.path("data");
        if (data != null && data.isArray()) for (JsonNode d : data) {
            try { out.add(LocalDate.parse(d.asText().trim().substring(0, 10))); } catch (Exception ignored) { /* not a date */ }
        }
        return new ArrayList<>(out);
    }

    private void pace() throws InterruptedException {
        synchronized (chainPace) {
            long wait = lastChainCallMs + CHAIN_SPACING_MS - System.currentTimeMillis();
            if (wait > 0) Thread.sleep(wait);
            lastChainCallMs = System.currentTimeMillis();
        }
    }

    /**
     * Dhan's chain: {@code data.last_price} and {@code data.oc}, keyed by strike as text
     * ("2500.000000"), each with {@code ce} and {@code pe} objects carrying last_price, oi,
     * volume and security_id. A leg Dhan omits is skipped; a field it omits stays null.
     */
    static BrokerModels.OptionChain parseOptionChain(JsonNode json, String underlyingSecurityId,
                                                     String expiry, String segment) {
        List<BrokerModels.OptionLeg> legs = new ArrayList<>();
        JsonNode data = json == null ? null : json.path("data");
        JsonNode oc = data == null ? null : data.path("oc");
        if (oc != null && oc.isObject()) {
            oc.fields().forEachRemaining(e -> {
                double strike;
                try { strike = Double.parseDouble(e.getKey().trim()); } catch (Exception ex) { return; }
                for (String side : List.of("ce", "pe")) {
                    JsonNode leg = e.getValue().path(side);
                    if (leg.isMissingNode() || leg.isNull() || !leg.isObject() || leg.isEmpty()) continue;
                    JsonNode greeks = leg.path("greeks");
                    legs.add(new BrokerModels.OptionLeg(strike, side.toUpperCase(Locale.ROOT),
                        leg.hasNonNull("security_id") ? leg.get("security_id").asText() : null,
                        nullableNum(leg, "last_price"), nullableNum(leg, "oi"), nullableNum(leg, "volume"),
                        nullableNum(leg, "previous_oi"),
                        greeks.isObject() ? nullableNum(greeks, "delta") : null,
                        greeks.isObject() ? nullableNum(greeks, "theta") : null,
                        positiveOrNull(nullableNum(leg, "implied_volatility")),
                        positiveOrNull(nullableNum(leg, "top_bid_price")),
                        positiveOrNull(nullableNum(leg, "top_ask_price"))));
                }
            });
        }
        legs.sort(java.util.Comparator.comparingDouble(BrokerModels.OptionLeg::strike));
        Double underlying = data == null ? null : nullableNum(data, "last_price");
        return new BrokerModels.OptionChain(underlyingSecurityId, expiry, underlying, legs, segment,
            LocalDateTime.now(IST).withNano(0).toString().replace('T', ' '));
    }

    private static Double nullableNum(JsonNode n, String field) {
        JsonNode v = n.get(field);
        return v == null || v.isNull() || !v.isNumber() && !v.isTextual() ? null
            : v.isNumber() ? v.asDouble() : parseOrNull(v.asText());
    }

    /** Dhan sends 0 for a book side or an IV it has no value for; 0 there means unknown. */
    private static Double positiveOrNull(Double v) {
        return v == null || v <= 0 ? null : v;
    }

    private static Double parseOrNull(String s) {
        try { return Double.parseDouble(s.trim()); } catch (Exception e) { return null; }
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) if (v != null && !v.isBlank() && !"\"\"".equals(v) && !"null".equals(v)) return v;
        return "";
    }

    // ── Historical candles, through the backfill engine's own request ───────

    @Override
    public Set<Interval> supportedIntervals() {
        // Dhan serves 1/5/15/25/60-minute intraday and daily. Weekly and monthly are folded from
        // daily by LiveCandleAggregator, the same way for every broker.
        return EnumSet.of(Interval.MIN_1, Interval.MIN_5, Interval.MIN_15, Interval.HOUR_1, Interval.DAY_1);
    }

    @Override
    public List<Candle> candles(BrokerAccount a, CandleRequest r) throws BrokerException {
        if (!supportedIntervals().contains(r.interval())) {
            throw new BrokerException("BACKFILL-INTERVAL",
                "Dhan does not serve " + r.interval() + " candles; they are folded from daily.");
        }
        Instrument ins = resolveInstrument(r.symbol(), r.securityIdHint(), r.exchangeSegmentHint());
        if (ins == null) throw new BrokerException("BACKFILL-MAPPING", "Dhan mapping missing for " + r.symbol() + ".");
        DhanHistoricalBackfillService svc = backfill.getIfAvailable();
        if (svc == null) throw new BrokerException("BACKFILL-UNAVAILABLE", "Dhan backfill service is not running.");
        boolean daily = r.interval() == Interval.DAY_1;
        int minutes = switch (r.interval()) {
            case MIN_1 -> 1; case MIN_5 -> 5; case MIN_15 -> 15; case HOUR_1 -> 60; default -> 0;
        };
        try {
            JsonNode json = svc.fetchCandlesForAdapter(a.clientId(), a.accessToken(), ins.securityId(),
                ins.exchangeSegment(), ins.instrumentType(), daily ? "DAILY" : "INTRADAY", minutes,
                r.from(), r.to());
            return parseCandles(json);
        } catch (Exception e) {
            throw new BrokerException("BACKFILL-DHAN", String.valueOf(e.getMessage()), e);
        }
    }

    /** Dhan returns parallel arrays; one Candle per timestamp, in IST. */
    static List<Candle> parseCandles(JsonNode json) {
        List<Candle> out = new ArrayList<>();
        JsonNode t = json == null ? null : json.path("timestamp");
        if (t == null || !t.isArray()) return out;
        for (int i = 0; i < t.size(); i++) {
            String time = LocalDateTime.ofInstant(Instant.ofEpochSecond(t.get(i).asLong()), IST)
                .format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
            out.add(new Candle(time, json.path("open").path(i).asDouble(), json.path("high").path(i).asDouble(),
                json.path("low").path(i).asDouble(), json.path("close").path(i).asDouble(),
                json.path("volume").path(i).asDouble()));
        }
        return out;
    }

    // ── Futures and options contracts, resolved from the instrument master ──

    /** The NSE_FNO instrument for a contract described by underlying, expiry, type and strike. */
    @SuppressWarnings("unchecked")
    Instrument resolveContract(BrokerModels.ContractRef c) {
        if (c == null || str(c.underlying()).isBlank() || c.expiry() == null) return null;
        String t = str(c.instrumentType()).toUpperCase(Locale.ROOT);
        boolean fut = "FUT".equals(t);
        if (!fut && (c.strike() == null || !("CE".equals(t) || "PE".equals(t)))) return null;
        try {
            var q = em.createNativeQuery(
                "SELECT security_id, UPPER(COALESCE(NULLIF(instrument,''),instrument_type)), underlying_symbol, "
              + "COALESCE(NULLIF(display_name,''),trading_symbol) FROM dhan_instruments "
              + "WHERE UPPER(COALESCE(exchange_segment,''))='NSE_FNO' AND UPPER(TRIM(underlying_symbol))=?1 "
              + "AND SUBSTRING(COALESCE(expiry_date,''),1,10)=?2 "
              + (fut ? "AND UPPER(COALESCE(instrument,'')) LIKE 'FUT%' "
                     : "AND UPPER(COALESCE(instrument,'')) LIKE 'OPT%' AND UPPER(COALESCE(option_type,''))=?3 "
                     + "AND ABS(strike_price - ?4) < 0.01 ")
              + "ORDER BY security_id LIMIT 1")
                .setParameter(1, str(c.underlying()).toUpperCase(Locale.ROOT))
                .setParameter(2, c.expiry().toString());
            if (!fut) q.setParameter(3, t).setParameter(4, c.strike());
            List<Object[]> rows = q.getResultList();
            if (rows.isEmpty()) return null;
            Object[] r = rows.get(0);
            return new Instrument(str(r[0]), "NSE_FNO", str(r[1]), str(r[2]), str(r[3]));
        } catch (Exception e) {
            return null;
        }
    }

    /** POST /v2/marketfeed/ltp with the contracts' NSE_FNO ids, up to 1000 a request. */
    @Override
    public Map<BrokerModels.ContractRef, Double> contractPrices(BrokerAccount a,
                                                                Collection<BrokerModels.ContractRef> contracts)
            throws BrokerException {
        Map<BrokerModels.ContractRef, Double> out = new HashMap<>();
        if (contracts == null || contracts.isEmpty()) return out;
        Map<String, List<BrokerModels.ContractRef>> byId = new LinkedHashMap<>();
        for (BrokerModels.ContractRef c : contracts) {
            Instrument ins = resolveContract(c);
            if (ins != null && !ins.securityId().isBlank()) byId.computeIfAbsent(ins.securityId(), k -> new ArrayList<>()).add(c);
        }
        if (byId.isEmpty()) return out;
        List<String> ids = new ArrayList<>(byId.keySet());
        for (int i = 0; i < ids.size(); i += 1000) {
            List<Long> chunk = new ArrayList<>();
            for (String id : ids.subList(i, Math.min(ids.size(), i + 1000))) {
                try { chunk.add(Long.parseLong(id.trim())); } catch (NumberFormatException ignored) {}
            }
            if (chunk.isEmpty()) continue;
            JsonNode json;
            try {
                json = mapper.readTree(http.postJson(DHAN_API + "/marketfeed/ltp", headers(a),
                    Map.of("NSE_FNO", chunk), 15000));
            } catch (Exception e) {
                throw new BrokerException("CONTRACT-PRICE-DHAN", String.valueOf(e.getMessage()), e);
            }
            JsonNode seg = json.path("data").path("NSE_FNO");
            for (Long id : chunk) {
                double ltp = seg.path(String.valueOf(id)).path("last_price").asDouble(0);
                if (ltp <= 0) continue;                       // absent, never zero
                for (BrokerModels.ContractRef c : byId.getOrDefault(String.valueOf(id), List.of())) out.put(c, ltp);
            }
        }
        return out;
    }

    /** Dhan's quote endpoint allows one request a second. */
    private final Object quotePace = new Object();
    private long lastQuoteCallMs = 0;

    /**
     * POST /v2/marketfeed/quote, equities (NSE_EQ) and contracts (NSE_FNO) in one request:
     * last_price, ohlc (whose close is the previous session's), average_price (the session VWAP),
     * volume and, for contracts, oi.
     */
    @Override
    public BrokerModels.DetailedQuotes detailedQuotes(BrokerAccount a, Collection<String> equities,
                                                      Collection<BrokerModels.ContractRef> contracts)
            throws BrokerException {
        if (a == null) throw new BrokerException("QUOTE-LOGIN", "No usable Dhan login (token missing or expired).");
        Map<String, String> eqIds = new LinkedHashMap<>();
        for (String sym : equities == null ? List.<String>of() : equities) {
            Instrument ins = resolveInstrument(sym, null, "NSE_EQ");
            if (ins != null && ins.securityId() != null && !ins.securityId().isBlank()) eqIds.put(ins.securityId().trim(), normalizeSymbol(sym));
        }
        Map<String, BrokerModels.ContractRef> fnoIds = new LinkedHashMap<>();
        for (BrokerModels.ContractRef c : contracts == null ? List.<BrokerModels.ContractRef>of() : contracts) {
            Instrument ins = resolveContract(c);
            if (ins != null && !ins.securityId().isBlank()) fnoIds.put(ins.securityId().trim(), c);
        }
        Map<String, BrokerModels.DetailedQuote> eqOut = new HashMap<>();
        Map<BrokerModels.ContractRef, BrokerModels.DetailedQuote> fnoOut = new HashMap<>();
        if (eqIds.isEmpty() && fnoIds.isEmpty()) return new BrokerModels.DetailedQuotes(eqOut, fnoOut);
        Map<String, List<Long>> body = new LinkedHashMap<>();
        for (String id : eqIds.keySet()) try { body.computeIfAbsent("NSE_EQ", k -> new ArrayList<>()).add(Long.parseLong(id)); } catch (NumberFormatException ignored) {}
        for (String id : fnoIds.keySet()) try { body.computeIfAbsent("NSE_FNO", k -> new ArrayList<>()).add(Long.parseLong(id)); } catch (NumberFormatException ignored) {}
        JsonNode json;
        try {
            synchronized (quotePace) {
                long wait = lastQuoteCallMs + 1100 - System.currentTimeMillis();
                if (wait > 0) Thread.sleep(wait);
                lastQuoteCallMs = System.currentTimeMillis();
            }
            json = mapper.readTree(http.postJson(DHAN_API + "/marketfeed/quote", headers(a), body, 15000));
        } catch (Exception e) {
            throw new BrokerException("DETAILED-QUOTE-DHAN", String.valueOf(e.getMessage()), e);
        }
        JsonNode data = json.path("data");
        for (Map.Entry<String, String> e : eqIds.entrySet()) {
            BrokerModels.DetailedQuote q = parseDetailedQuote(data.path("NSE_EQ").path(e.getKey()));
            if (q != null) eqOut.put(e.getValue(), q);
        }
        for (Map.Entry<String, BrokerModels.ContractRef> e : fnoIds.entrySet()) {
            BrokerModels.DetailedQuote q = parseDetailedQuote(data.path("NSE_FNO").path(e.getKey()));
            if (q != null) fnoOut.put(e.getValue(), q);
        }
        return new BrokerModels.DetailedQuotes(eqOut, fnoOut);
    }

    /** Ids from the instrument master in one query, then /marketfeed/quote at its limit of 1,000 instruments a request. */
    @Override
    @SuppressWarnings("unchecked")
    public List<BrokerModels.ListedOption> listedOptions(BrokerAccount a, Collection<String> underlyings, LocalDate expiry) throws BrokerException {
        if (a == null) throw new BrokerException("QUOTE-LOGIN", "No usable Dhan login (token missing or expired).");
        if (underlyings.isEmpty()) return List.of();
        List<Object[]> rows = em.createNativeQuery(
                "SELECT DISTINCT ON (security_id) security_id, UPPER(TRIM(underlying_symbol)), UPPER(option_type), strike_price, lot_size "
              + "FROM dhan_instruments WHERE exchange_segment='NSE_FNO' AND UPPER(COALESCE(instrument,'')) LIKE 'OPT%' "
              + "AND SUBSTRING(COALESCE(expiry_date,''),1,10)=:e AND UPPER(TRIM(underlying_symbol)) IN (:u) "
              + "AND UPPER(COALESCE(option_type,'')) IN ('CE','PE') AND strike_price > 0 AND security_id ~ '^[0-9]+$' ORDER BY security_id")
            .setParameter("e", expiry.toString()).setParameter("u", underlyings).getResultList();
        List<BrokerModels.ListedOption> out = new ArrayList<>();
        for (int i = 0; i < rows.size(); i += 1000) {
            List<Object[]> part = rows.subList(i, Math.min(rows.size(), i + 1000));
            JsonNode json;
            try {
                synchronized (quotePace) {
                    long wait = lastQuoteCallMs + 1100 - System.currentTimeMillis();
                    if (wait > 0) Thread.sleep(wait);
                    lastQuoteCallMs = System.currentTimeMillis();
                }
                json = mapper.readTree(http.postJson(DHAN_API + "/marketfeed/quote", headers(a),
                    Map.of("NSE_FNO", part.stream().map(r -> Long.parseLong(str(r[0]))).toList()), 30000));
            } catch (Exception e) {
                throw new BrokerException("LISTED-OPTIONS-DHAN", String.valueOf(e.getMessage()), e);
            }
            out.addAll(parseListed(part, json.path("data").path("NSE_FNO")));
        }
        return out;
    }

    /** Rows of [id, underlying, CE|PE, strike, lot] joined with their quotes. */
    static List<BrokerModels.ListedOption> parseListed(List<Object[]> rows, JsonNode quotes) {
        List<BrokerModels.ListedOption> out = new ArrayList<>();
        for (Object[] r : rows) {
            JsonNode q = quotes.path(str(r[0]));
            int lot = r[4] instanceof Number n ? n.intValue() : 0;
            out.add(new BrokerModels.ListedOption(str(r[1]), str(r[2]), ((Number) r[3]).doubleValue(), str(r[0]), lot > 0 ? lot : null,
                positiveOrNull(nullableNum(q, "last_price")), positiveOrNull(nullableNum(q, "oi")), positiveOrNull(nullableNum(q, "volume"))));
        }
        return out;
    }

    /** One instrument of a /marketfeed/quote answer; null when it carries no price. */
    static BrokerModels.DetailedQuote parseDetailedQuote(JsonNode q) {
        if (q == null || q.isMissingNode() || !q.isObject()) return null;
        Double ltp = positiveOrNull(nullableNum(q, "last_price"));
        if (ltp == null) return null;
        JsonNode ohlc = q.path("ohlc");
        return new BrokerModels.DetailedQuote(ltp,
            ohlc.isObject() ? positiveOrNull(nullableNum(ohlc, "close")) : null,
            positiveOrNull(nullableNum(q, "average_price")),
            positiveOrNull(nullableNum(q, "oi")),
            positiveOrNull(nullableNum(q, "volume")),
            ohlc.isObject() ? positiveOrNull(nullableNum(ohlc, "open")) : null,
            ohlc.isObject() ? positiveOrNull(nullableNum(ohlc, "high")) : null,
            ohlc.isObject() ? positiveOrNull(nullableNum(ohlc, "low")) : null,
            q.hasNonNull("last_trade_time") ? q.get("last_trade_time").asText() : null);
    }

    /** Daily open interest from /charts/historical, which the backfill asks with oi=true for contracts. */
    @Override
    public Map<LocalDate, Double> contractDailyOpenInterest(BrokerAccount a, BrokerModels.ContractRef contract,
                                                            LocalDate from, LocalDate to) throws BrokerException {
        Instrument ins = resolveContract(contract);
        if (ins == null) throw new BrokerException("CONTRACT-MAPPING", "No Dhan contract listed for " + contract + ".");
        DhanHistoricalBackfillService svc = backfill.getIfAvailable();
        if (svc == null) throw new BrokerException("BACKFILL-UNAVAILABLE", "Dhan backfill service is not running.");
        try {
            return parseDailyOpenInterest(svc.fetchCandlesForAdapter(a.clientId(), a.accessToken(), ins.securityId(),
                "NSE_FNO", ins.instrumentType(), "DAILY", 0, from, to));
        } catch (Exception e) {
            throw new BrokerException("CONTRACT-OI-DHAN", String.valueOf(e.getMessage()), e);
        }
    }

    static Map<LocalDate, Double> parseDailyOpenInterest(JsonNode json) {
        Map<LocalDate, Double> out = new java.util.TreeMap<>();
        JsonNode t = json == null ? null : json.path("timestamp");
        JsonNode oi = json == null ? null : json.path("open_interest");
        if (t == null || !t.isArray() || oi == null || !oi.isArray()) return out;
        for (int i = 0; i < t.size() && i < oi.size(); i++) {
            double v = oi.path(i).asDouble(0);
            if (v <= 0) continue;
            out.put(LocalDateTime.ofInstant(Instant.ofEpochSecond(t.get(i).asLong()), IST).toLocalDate(), v);
        }
        return out;
    }

    @Override
    public List<Candle> contractDailyCandles(BrokerAccount a, BrokerModels.ContractRef contract,
                                             LocalDate from, LocalDate to) throws BrokerException {
        Instrument ins = resolveContract(contract);
        if (ins == null) throw new BrokerException("CONTRACT-MAPPING", "No Dhan contract listed for " + contract + ".");
        DhanHistoricalBackfillService svc = backfill.getIfAvailable();
        if (svc == null) throw new BrokerException("BACKFILL-UNAVAILABLE", "Dhan backfill service is not running.");
        try {
            return parseCandles(svc.fetchCandlesForAdapter(a.clientId(), a.accessToken(), ins.securityId(),
                "NSE_FNO", ins.instrumentType(), "DAILY", 0, from, to));
        } catch (Exception e) {
            throw new BrokerException("CONTRACT-HISTORY-DHAN", String.valueOf(e.getMessage()), e);
        }
    }

    @Override
    public List<BrokerModels.ContractBar> contractDailyHistory(BrokerAccount a, BrokerModels.ContractRef contract, String instrumentId,
                                                               LocalDate from, LocalDate to) throws BrokerException {
        if (a == null) throw new BrokerException("CONTRACT-LOGIN", "No usable Dhan login (token missing or expired).");
        // The id from Dhan's own chain first: a strike listed since the last instrument download has no row here.
        Instrument ins = instrumentId != null && !instrumentId.isBlank()
            ? new Instrument(instrumentId, "NSE_FNO", "FUT".equals(contract.instrumentType()) ? "FUTSTK" : "OPTSTK", contract.underlying(), "")
            : resolveContract(contract);
        if (ins == null) throw new BrokerException("CONTRACT-MAPPING", "No Dhan contract listed for " + contract + ".");
        DhanHistoricalBackfillService svc = backfill.getIfAvailable();
        if (svc == null) throw new BrokerException("BACKFILL-UNAVAILABLE", "Dhan backfill service is not running.");
        try {
            return parseContractBars(svc.fetchCandlesForAdapter(a.clientId(), a.accessToken(), ins.securityId(),
                "NSE_FNO", ins.instrumentType(), "DAILY", 0, from, to));
        } catch (Exception e) {
            // DH-907 is "no data present": the contract is listed and has never traded.
            if (String.valueOf(e.getMessage()).contains("DH-907")) return List.of();
            throw new BrokerException("CONTRACT-HISTORY-DHAN", String.valueOf(e.getMessage()), e);
        }
    }

    static List<BrokerModels.ContractBar> parseContractBars(JsonNode json) {
        List<BrokerModels.ContractBar> out = new ArrayList<>();
        JsonNode oi = json == null ? null : json.path("open_interest");
        int i = 0;
        for (Candle c : parseCandles(json)) {
            JsonNode v = oi == null ? null : oi.path(i++);
            out.add(new BrokerModels.ContractBar(LocalDate.parse(c.time().substring(0, 10)), c.open(), c.high(), c.low(), c.close(),
                c.volume(), v != null && v.isNumber() ? v.asDouble() : null));
        }
        return out;
    }

    // ── Instrument lookup (moved from TradingController) ─────────────────────

    record Instrument(String securityId, String exchangeSegment, String instrumentType,
                      String underlyingSymbol, String tradingSymbol) {
        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("securityId", securityId);
            m.put("exchangeSegment", exchangeSegment);
            m.put("instrumentType", instrumentType);
            m.put("underlyingSymbol", underlyingSymbol);
            m.put("tradingSymbol", tradingSymbol);
            return m;
        }
    }

    @SuppressWarnings("unchecked")
    Instrument resolveInstrument(String symbol, String requestedSecurityId, String requestedExchangeSegment) {
        String normalizedSymbol = normalizeSymbol(symbol);
        String securityId = str(requestedSecurityId);
        String exchangeSegment = str(requestedExchangeSegment).toUpperCase(Locale.ROOT);
        if (normalizedSymbol.isBlank()) return null;
        StringBuilder sql = new StringBuilder(
            "SELECT security_id,COALESCE(NULLIF(exchange_segment,''),'NSE_EQ'),"
          + "COALESCE(NULLIF(instrument_type,''),NULLIF(instrument,''),'EQUITY'),underlying_symbol,"
          + "COALESCE(NULLIF(trading_symbol,''),symbol_name) FROM dhan_instruments "
          + "WHERE security_id IS NOT NULL AND security_id<>'' AND COALESCE(underlying_symbol,'')<>'' "
          + "AND UPPER(COALESCE(exchange_segment,'')) IN ('NSE_EQ','BSE_EQ') ");
        List<Object> params = new ArrayList<>();
        if (!securityId.isBlank()) {
            sql.append("AND security_id=? ");
            params.add(securityId);
        } else {
            sql.append("AND ").append(normalizedSql("underlying_symbol")).append("=? ");
            params.add(normalizedSymbol);
        }
        if (!exchangeSegment.isBlank()) {
            sql.append("AND UPPER(exchange_segment)=? ");
            params.add(exchangeSegment);
        }
        sql.append("ORDER BY CASE WHEN exchange_segment='NSE_EQ' THEN 0 WHEN exchange_segment='BSE_EQ' THEN 1 ELSE 2 END LIMIT 5");
        try {
            var query = em.createNativeQuery(sql.toString());
            for (int i = 0; i < params.size(); i++) query.setParameter(i + 1, params.get(i));
            for (Object[] row : (List<Object[]>) query.getResultList()) {
                String underlying = str(row[3]);
                if (!normalizeSymbol(underlying).equals(normalizedSymbol)) continue;
                return new Instrument(str(row[0]), str(row[1]), str(row[2]), underlying, str(row[4]));
            }
        } catch (Exception ignored) {}
        return null;
    }

    static String normalizeSymbol(String symbol) {
        String s = str(symbol).toUpperCase(Locale.ROOT).replace(".NS", "").replace(".BO", "").replace(" ", "");
        for (String suffix : List.of("-EQ", "-BE", "-BZ", "-SM", "-ST")) {
            if (s.endsWith(suffix)) return s.substring(0, s.length() - suffix.length());
        }
        return s;
    }

    private static String normalizedSql(String column) {
        return "UPPER(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(TRIM(COALESCE(" + column
            + ",'')),'.NS',''),'.BO',''),'-EQ',''),'-BE',''),'-BZ',''),'-SM',''),'-ST',''),' ',''))";
    }

    private static String str(Object v) { return v == null ? "" : String.valueOf(v).trim(); }

    private static double num(Object v) {
        if (v instanceof Number n) return n.doubleValue();
        try { return v == null ? 0 : Double.parseDouble(String.valueOf(v)); } catch (Exception e) { return 0; }
    }
}
