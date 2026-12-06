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

    @Override
    public OrderResult placeOrder(BrokerAccount account, OrderRequest req) throws BrokerException {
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
                num(q.get("low")), num(q.get("close")), num(q.get("volume")), str(q.get("updatedAt"))));
        }
        return out;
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
