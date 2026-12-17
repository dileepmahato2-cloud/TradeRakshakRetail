package com.traderakshak.service;

import jakarta.persistence.EntityManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.traderakshak.util.DateUtil;
import java.util.*;

/**
 * Sector &amp; Price-Wise Opportunity Scanner.
 *
 * <p>Finds sectors and stocks turning before the broader market does - in either direction. It
 * runs on the Nifty 500 constituents, which is the same universe the Market Health Checkup uses,
 * read the same way ({@code stock_index_membership} where {@code index_key = 'NIFTY_500'}).
 *
 * <h2>Why this computes its own sector aggregates</h2>
 *
 * <p>It would be better to read sector health from the Market Health Checkup, and that was the
 * first thing checked. Market Health has no sector dimension: it reports breadth, DMA
 * percentages and a composite trend for the universe as a whole. The one sector pipeline that
 * exists - {@code SectorTrendService} writing {@code sector_data} - reads a {@code market_data}
 * table that is empty, so {@code /sector-intelligence/{sector}} answers {@code total_stocks: 0}
 * with neutral placeholders for every real sector and {@code sector_data} has never held a row.
 *
 * <p>So the sector layer is built here, but NOT by recomputing market health. It aggregates the
 * same per-stock facts Market Health already derives from stored daily candles - close, previous
 * close, DMA20, DMA50, volume against its own 20-session average - grouped by the constituent's
 * industry. Market Health's own numbers are consumed unchanged, as the market CONTEXT that
 * decides whether a weakening sector counts as early (market still firm) or as confirmation
 * (market already weak). Nothing in that module is read for sector data, written to, or altered.
 *
 * <h2>Early versus confirmed</h2>
 *
 * <p>The distinction this screen exists for. A confirmed signal is one where the move has already
 * happened: price through both moving averages, momentum negative, relative strength negative.
 * An early signal is deterioration that has NOT yet done that - still above the slower average,
 * but losing ground on most other measures. The two are produced by one scoring pass and one
 * label per stock, so a stock can never be returned as both bullish and bearish at once.
 *
 * <p>A stock is never called bearish for being cheap or for having a low RSI alone: a single
 * condition is never enough for any label, which is what keeps a market-wide selloff from
 * painting every constituent bearish.
 */
@Service
public class SectorOpportunityService {

    private static final Logger log = LoggerFactory.getLogger(SectorOpportunityService.class);

    /**
     * Sessions read per symbol. DMA50 needs 50; the 250 is for RSI, whose Wilder smoothing keeps
     * a trace of its starting point for about 100 sessions. Until 2026-12-17 this was 60 and RSI
     * was given only the newest 30 closes, which put it up to 11 points off TA-Lib.
     */
    private static final int LOOKBACK = 250;
    /** Below this a symbol cannot be judged: no DMA50, no RSI, no verdict. */
    private static final int MIN_BARS = 50;
    /** The window used for the lower-high / lower-low test, in sessions. */
    private static final int SWING_WINDOW = 10;

    private final EntityManager em;
    private final TechnicalIndicatorEngine indicators;
    private final MarketRegimeService marketRegime;

    public SectorOpportunityService(EntityManager em, TechnicalIndicatorEngine indicators,
                                    MarketRegimeService marketRegime) {
        this.em = em;
        this.indicators = indicators;
        this.marketRegime = marketRegime;
    }

    // ───────────────────────────────────────────────────────────── price segments

    /**
     * The four price bands, on the latest completed close.
     *
     * <p>Boundaries are half-open upwards so they cannot overlap: a stock at exactly 50.00 is in
     * the first band and nowhere else. Expressed as a range rather than hard-coded symbol lists,
     * so a stock moves band on its own when its close crosses.
     */
    public enum Segment {
        S0_50("Rs 0-50", 0, 50),
        S51_100("Rs 51-100", 50, 100),
        S101_300("Rs 101-300", 100, 300),
        S300_PLUS("Above Rs 300", 300, Double.MAX_VALUE);

        private final String label; private final double lo, hi;
        Segment(String label, double lo, double hi) { this.label = label; this.lo = lo; this.hi = hi; }
        public String label() { return label; }
        public static Segment of(double close) {
            for (Segment s : values()) if (close > s.lo && close <= s.hi) return s;
            return S0_50;   // a zero or negative close cannot be banded; it is excluded earlier
        }
    }

    // ───────────────────────────────────────────────────────────────── stock state

    /** Everything one constituent contributes, from one pass over its stored sessions. */
    private record Stock(String symbol, String companyName, String sector,
                         double close, double prevClose,
                         double dma20, double dma50, double rsi, double rsiPrev,
                         double volume, double avgVol20,
                         double recentHigh, double priorHigh,
                         double recentLow, double priorLow,
                         double recentRange, double priorRange,
                         String lastSession,
                         double returnPct) {}

    @SuppressWarnings("unchecked")
    private List<String> nifty500() {
        try {
            List<String> syms = em.createNativeQuery(
                "SELECT DISTINCT UPPER(TRIM(symbol)) FROM stock_index_membership "
              + "WHERE index_key = 'NIFTY_500' AND COALESCE(is_active,1) = 1 "
              + "AND COALESCE(symbol,'') <> ''").getResultList();
            return syms == null ? List.of() : syms;
        } catch (Exception e) {
            log.debug("[SectorScanner] Nifty 500 membership unavailable: {}", e.getMessage());
            return List.of();
        }
    }

    /** Constituent -> industry, which is the only usable sector source for this universe. */
    @SuppressWarnings("unchecked")
    private Map<String, String> sectorsOf(Map<String, String> names) {
        Map<String, String> out = new HashMap<>();
        try {
            // stock_master.sector is NOT used: it holds one distinct value across every row, so
            // grouping by it would put the whole index in a single sector.
            List<Object[]> rows = em.createNativeQuery(
                "SELECT UPPER(TRIM(symbol)), NULLIF(TRIM(COALESCE(industry,'')),''), "
              + "       NULLIF(TRIM(COALESCE(company_name,'')),'') "
              + "FROM stock_index_membership "
              + "WHERE index_key = 'NIFTY_500' AND COALESCE(is_active,1) = 1").getResultList();
            for (Object[] r : rows) {
                if (r[0] == null) continue;
                String sym = String.valueOf(r[0]);
                out.put(sym, r[1] == null ? "Unclassified" : String.valueOf(r[1]));
                if (r[2] != null) names.put(sym, String.valueOf(r[2]));
            }
        } catch (Exception e) {
            log.debug("[SectorScanner] Industry lookup unavailable: {}", e.getMessage());
        }
        return out;
    }

    /**
     * Per-symbol state, in two statements rather than one per symbol.
     *
     * <p>The aggregate pass mirrors the one Market Health already runs; the close series is read
     * separately because RSI needs the ordered values, not a summary of them.
     */
    @SuppressWarnings("unchecked")
    private List<Stock> loadStocks() {
        List<String> syms = nifty500();
        if (syms.isEmpty()) return List.of();
        Map<String, String> names = new HashMap<>();
        Map<String, String> sectors = sectorsOf(names);

        // Ordered closes per symbol, newest first, for RSI and the swing tests.
        Map<String, List<Double>> closes = new HashMap<>();
        Map<String, List<Double>> highs  = new HashMap<>();
        Map<String, List<Double>> lows   = new HashMap<>();
        Map<String, double[]> volumes    = new HashMap<>();   // [lastVol, avgVol20]
        Map<String, String> sessionDates = new HashMap<>();
        try {
            List<Object[]> rows = em.createNativeQuery(
                "SELECT sym, close, high, low, vol, rn, td FROM ("
              + "  SELECT UPPER(TRIM(symbol)) AS sym, close, high, low, trade_date AS td,"
              + "         COALESCE(total_volume, volume) AS vol,"
              + "         ROW_NUMBER() OVER (PARTITION BY UPPER(TRIM(symbol))"
              + "                            ORDER BY trade_date DESC) AS rn"
              + "  FROM broker_market_candles"
              + "  WHERE UPPER(COALESCE(candle_mode,'')) = 'DAILY' AND close > 0"
              + "    AND UPPER(TRIM(symbol)) IN (:syms)"
              + ") z WHERE rn <= " + LOOKBACK + " ORDER BY sym, rn")
                .setParameter("syms", syms).getResultList();
            for (Object[] r : rows) {
                String sym = String.valueOf(r[0]);
                closes.computeIfAbsent(sym, k -> new ArrayList<>()).add(d(r[1]));
                highs .computeIfAbsent(sym, k -> new ArrayList<>()).add(d(r[2]));
                lows  .computeIfAbsent(sym, k -> new ArrayList<>()).add(d(r[3]));
                int rn = (int) d(r[5]);
                if (rn == 1 && r.length > 6 && r[6] != null) {
                    sessionDates.put(sym, String.valueOf(r[6]).substring(0, Math.min(10,
                        String.valueOf(r[6]).length())));
                }
                double v = d(r[4]);
                double[] acc = volumes.computeIfAbsent(sym, k -> new double[]{0, 0, 0});
                if (rn == 1) acc[0] = v;
                else if (rn <= 21) { acc[1] += v; acc[2] += 1; }
            }
        } catch (Exception e) {
            log.warn("[SectorScanner] Candle read failed: {}", e.getMessage());
            return List.of();
        }

        List<Stock> out = new ArrayList<>();
        for (Map.Entry<String, List<Double>> e : closes.entrySet()) {
            String sym = e.getKey();
            List<Double> c = e.getValue();                 // newest first
            if (c.size() < MIN_BARS) continue;             // no verdict without history

            double close = c.get(0), prev = c.get(1);
            double dma20 = avg(c, 20), dma50 = avg(c, 50);

            // RSI wants oldest-first, and the previous session's RSI comes from the same series
            // one bar back - so "deteriorating momentum" is a change, not a level.
            List<Double> asc = new ArrayList<>(c);
            Collections.reverse(asc);
            double rsi = asc.size() >= 15 ? round2(indicators.rsi(asc, 14)) : 0;
            double rsiPrev = asc.size() >= 16
                ? round2(indicators.rsi(asc.subList(0, asc.size() - 1), 14)) : rsi;

            List<Double> h = highs.get(sym), l = lows.get(sym);
            double recentHigh = max(h, 0, SWING_WINDOW), priorHigh = max(h, SWING_WINDOW, SWING_WINDOW * 2);
            double recentLow  = min(l, 0, SWING_WINDOW), priorLow  = min(l, SWING_WINDOW, SWING_WINDOW * 2);

            double[] v = volumes.getOrDefault(sym, new double[]{0, 0, 0});
            double avgVol = v[2] > 0 ? v[1] / v[2] : 0;

            double retPct = prev > 0 ? round2((close - prev) / prev * 100) : 0;

            // Volatility as the average daily range over two adjacent windows. Rising range is
            // what "increasing downside risk" means here - a stock whose daily swing is widening
            // is one whose stop is further away, whichever way it eventually breaks.
            double recentRange = avgRange(h, l, 0, SWING_WINDOW);
            double priorRange  = avgRange(h, l, SWING_WINDOW, SWING_WINDOW * 2);

            out.add(new Stock(sym, names.get(sym), sectors.getOrDefault(sym, "Unclassified"),
                close, prev, round2(dma20), round2(dma50), rsi, rsiPrev,
                v[0], round2(avgVol), recentHigh, priorHigh, recentLow, priorLow,
                recentRange, priorRange, sessionDates.get(sym), retPct));
        }
        return out;
    }

    // ────────────────────────────────────────────────────────────── stock verdict

    /** One label per stock, plus the reasons that produced it. */
    private record Verdict(String signal, List<String> reasons, int bullScore, int bearScore) {}

    /**
     * Score both directions, then award a single label to whichever side is clearly ahead.
     *
     * <p>Scoring both and comparing - rather than testing bearish conditions and then bullish
     * ones - is what makes a contradictory pair impossible: there is one winner by construction.
     * A tie is HOLD, which is the honest answer for a stock pulling in both directions.
     */
    private Verdict judge(Stock s, double indexReturnPct) {
        List<String> bear = new ArrayList<>(), bull = new ArrayList<>();

        boolean belowDma20 = s.dma20() > 0 && s.close() < s.dma20();
        boolean belowDma50 = s.dma50() > 0 && s.close() < s.dma50();
        boolean aboveDma20 = s.dma20() > 0 && s.close() > s.dma20();
        boolean aboveDma50 = s.dma50() > 0 && s.close() > s.dma50();

        if (belowDma20) bear.add("Price below the 20-day average");
        if (belowDma50) bear.add("Price below the 50-day average");
        if (aboveDma20) bull.add("Price above the 20-day average");
        if (aboveDma50) bull.add("Price above the 50-day average");

        // Momentum as a CHANGE, not a level. A low RSI alone is not weakness - it is often where
        // a recovery starts - so what counts is RSI falling, and falling through the midline.
        if (s.rsi() > 0 && s.rsi() < s.rsiPrev() - 1) bear.add("RSI falling (" + s.rsiPrev() + " to " + s.rsi() + ")");
        if (s.rsi() > 0 && s.rsi() > s.rsiPrev() + 1) bull.add("RSI rising (" + s.rsiPrev() + " to " + s.rsi() + ")");
        if (s.rsi() > 0 && s.rsi() < 45 && s.rsi() < s.rsiPrev()) bear.add("RSI below 45 and still falling");
        if (s.rsi() > 55 && s.rsi() > s.rsiPrev()) bull.add("RSI above 55 and rising");

        // Relative strength against the index, which is the whole point of finding a sector
        // turning while the market has not.
        double rs = round2(s.returnPct() - indexReturnPct);
        if (rs < -0.5) bear.add("Underperforming the index by " + Math.abs(rs) + "%");
        if (rs > 0.5)  bull.add("Outperforming the index by " + rs + "%");

        // Volume has to agree with the direction. Heavy volume on a down day is distribution;
        // the same volume on an up day is accumulation. Volume alone says nothing.
        boolean heavy = s.avgVol20() > 0 && s.volume() > s.avgVol20();
        if (heavy && s.close() < s.prevClose()) bear.add("Above-average volume on a down session");
        if (heavy && s.close() > s.prevClose()) bull.add("Above-average volume on an up session");

        // Structure: lower highs AND lower lows, measured between two adjacent windows.
        if (s.priorHigh() > 0 && s.recentHigh() < s.priorHigh()
            && s.priorLow() > 0 && s.recentLow() < s.priorLow()) {
            bear.add("Lower highs and lower lows over the last " + SWING_WINDOW + " sessions");
        }
        if (s.priorHigh() > 0 && s.recentHigh() > s.priorHigh()
            && s.priorLow() > 0 && s.recentLow() > s.priorLow()) {
            bull.add("Higher highs and higher lows over the last " + SWING_WINDOW + " sessions");
        }

        // Support breakdown: the prior window's low is the level that held. Closing under it is
        // a break of that level, which is a different fact from simply being below an average.
        if (s.priorLow() > 0 && s.close() < s.priorLow()) {
            bear.add("Closed below the prior " + SWING_WINDOW + "-session low of " + s.priorLow());
        }
        if (s.priorHigh() > 0 && s.close() > s.priorHigh()) {
            bull.add("Closed above the prior " + SWING_WINDOW + "-session high of " + s.priorHigh());
        }

        // Widening range alongside weakness is rising downside risk. On its own it is not
        // direction - a stock can widen its range on the way up - so it only counts when the
        // session itself was down.
        if (s.priorRange() > 0 && s.recentRange() > s.priorRange() * 1.2
            && s.close() < s.prevClose()) {
            bear.add("Daily range widening (" + s.priorRange() + " to " + s.recentRange() + ")");
        }

        int bearScore = bear.size(), bullScore = bull.size();

        // Confirmed needs the move to have happened: through BOTH averages, and at least three
        // agreeing conditions. Early is deterioration that has not got there yet - which is why
        // it requires the slower average to still be intact on the bearish side.
        String signal;
        if (bearScore >= 3 && belowDma20 && belowDma50 && bearScore > bullScore) {
            signal = "SELL";
        } else if (bullScore >= 3 && aboveDma20 && aboveDma50 && bullScore > bearScore) {
            signal = "BUY";
        } else if (bearScore >= 2 && bearScore > bullScore && !belowDma50) {
            signal = "EARLY_BEARISH";
        } else if (bullScore >= 2 && bullScore > bearScore && !aboveDma50) {
            signal = "EARLY_BULLISH";
        } else {
            signal = "HOLD";
        }
        List<String> reasons = switch (signal) {
            case "SELL", "EARLY_BEARISH" -> bear;
            case "BUY", "EARLY_BULLISH"  -> bull;
            default -> bearScore >= bullScore ? bear : bull;
        };
        return new Verdict(signal, reasons, bullScore, bearScore);
    }

    // ───────────────────────────────────────────────────────────── sector verdict

    /**
     * How a sector is classified, against the market's own state.
     *
     * <p>"Early" is a comparison, not a threshold: a sector deteriorating while the market is
     * still neutral or bullish is early weakness; the same sector once the market has rolled over
     * is confirmation. That is why the market trend is an input here rather than a filter
     * applied afterwards.
     */
    private String classifySector(double pctAbove20, double pctAbove50, double relStrength,
                                  double avgRsiChange, boolean marketBearish) {
        boolean weak = pctAbove50 < 50 && relStrength < 0;
        boolean deteriorating = (pctAbove20 < 50 || avgRsiChange < 0) && relStrength < 0;
        boolean improving = pctAbove20 >= 50 && relStrength > 0 && avgRsiChange > 0;

        if (weak && pctAbove20 < 35 && relStrength < -0.5) return "BEARISH_CONFIRMATION";
        if (deteriorating && !marketBearish) return "EARLY_WEAKNESS";
        if (deteriorating) return "BEARISH_CONFIRMATION";
        if (improving) return "IMPROVING";
        return "NEUTRAL";
    }

    // ──────────────────────────────────────────────────────────────────── the scan

    /** The whole scanner payload: market context, sectors, and stocks by price segment. */
    public Map<String, Object> scan() {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Stock> stocks = loadStocks();

        if (stocks.isEmpty()) {
            out.put("success", false);
            out.put("message", "No Nifty 500 constituent has enough stored daily history to scan. "
                + "This needs stock_index_membership populated for NIFTY_500 and at least "
                + MIN_BARS + " daily candles per symbol.");
            out.put("sectors", List.of());
            out.put("segments", List.of());
            return out;
        }

        // Market context, read from the existing Market Health Checkup - not recomputed.
        Map<String, Object> health = marketRegime.marketHealth();
        // When the Checkup could not produce a reading there is no market trend to quote. It
        // used to default to NEUTRAL here, so the screen showed "Market NEUTRAL" over a reading
        // that did not exist. Sectors are still classified, as if the market were not bearish,
        // and the payload says that is what happened.
        boolean healthOk = health != null && Boolean.TRUE.equals(health.get("success"))
            && health.get("composite_trend") != null;
        String marketTrend = healthOk ? String.valueOf(health.get("composite_trend")) : null;
        boolean marketBearish = marketTrend != null
            && marketTrend.toUpperCase(Locale.ROOT).contains("BEAR");

        // The index's own session move: the equal-weighted average of its constituents, which is
        // the benchmark every relative-strength figure below is measured against.
        double indexReturn = round2(stocks.stream().mapToDouble(Stock::returnPct).average().orElse(0));

        Map<String, List<Map<String, Object>>> bySector = new TreeMap<>();
        Map<String, Map<String, Object>> segmentTotals = new LinkedHashMap<>();
        for (Segment seg : Segment.values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("segment", seg.name());
            m.put("label", seg.label());
            m.put("total_stocks", 0);
            m.put("buy", 0); m.put("hold", 0); m.put("sell", 0);
            m.put("early_bullish", 0); m.put("early_bearish", 0);
            m.put("health_score_sum", 0.0);
            segmentTotals.put(seg.name(), m);
        }

        List<Map<String, Object>> rows = new ArrayList<>(stocks.size());
        for (Stock s : stocks) {
            if (s.close() <= 0) continue;
            Verdict v = judge(s, indexReturn);
            Segment seg = Segment.of(s.close());

            // A 0-100 reading of how much of the evidence points up, so a segment can be
            // averaged. Neutral is 50 when nothing points either way.
            int total = v.bullScore() + v.bearScore();
            double healthScore = total == 0 ? 50.0
                : round2(100.0 * v.bullScore() / total);

            Map<String, Object> r = new LinkedHashMap<>();
            r.put("symbol", s.symbol());
            r.put("stock_name", s.companyName() == null ? s.symbol() : s.companyName());
            r.put("sector", s.sector());
            // The session this verdict was computed from - not the time the request was served.
            // A screen that says "updated now" over figures from a three-day-old close is how a
            // stale panel passes as a live one.
            r.put("last_updated", s.lastSession());
            r.put("current_price", round2(s.close()));
            r.put("price_segment", seg.name());
            r.put("price_segment_label", seg.label());
            r.put("stock_health_score", healthScore);
            r.put("relative_strength", round2(s.returnPct() - indexReturn));
            r.put("rsi", s.rsi());
            r.put("rsi_previous", s.rsiPrev());
            r.put("trend", s.close() > s.dma50() ? "Up" : s.close() < s.dma50() ? "Down" : "Flat");
            r.put("volume_ratio", s.avgVol20() > 0 ? round2(s.volume() / s.avgVol20()) : null);
            r.put("signal", v.signal());
            r.put("signal_reasons", v.reasons());
            r.put("dma20", s.dma20());
            r.put("dma50", s.dma50());
            r.put("return_pct", s.returnPct());
            rows.add(r);

            Map<String, Object> st = segmentTotals.get(seg.name());
            st.put("total_stocks", (int) st.get("total_stocks") + 1);
            st.put("health_score_sum", (double) st.get("health_score_sum") + healthScore);
            switch (v.signal()) {
                case "BUY" -> st.put("buy", (int) st.get("buy") + 1);
                case "SELL" -> st.put("sell", (int) st.get("sell") + 1);
                case "EARLY_BULLISH" -> st.put("early_bullish", (int) st.get("early_bullish") + 1);
                case "EARLY_BEARISH" -> st.put("early_bearish", (int) st.get("early_bearish") + 1);
                default -> st.put("hold", (int) st.get("hold") + 1);
            }
            bySector.computeIfAbsent(s.sector(), k -> new ArrayList<>()).add(r);
        }

        // Finish the segment averages and drop the running sum.
        for (Map<String, Object> st : segmentTotals.values()) {
            int n = (int) st.get("total_stocks");
            st.put("avg_health_score", n == 0 ? null
                : round2((double) st.get("health_score_sum") / n));
            st.remove("health_score_sum");
        }

        // ── sector aggregates ──────────────────────────────────────────────────
        List<Map<String, Object>> sectorRows = new ArrayList<>();
        Map<String, Stock> bySymbol = new HashMap<>();
        for (Stock s : stocks) bySymbol.put(s.symbol(), s);

        for (Map.Entry<String, List<Map<String, Object>>> e : bySector.entrySet()) {
            List<Map<String, Object>> members = e.getValue();
            int n = members.size();
            int above20 = 0, above50 = 0, buy = 0, sell = 0, hold = 0, eb = 0, ebear = 0;
            double retSum = 0, rsiChangeSum = 0, healthSum = 0;
            for (Map<String, Object> m : members) {
                Stock s = bySymbol.get(String.valueOf(m.get("symbol")));
                if (s != null) {
                    if (s.dma20() > 0 && s.close() > s.dma20()) above20++;
                    if (s.dma50() > 0 && s.close() > s.dma50()) above50++;
                    retSum += s.returnPct();
                    rsiChangeSum += (s.rsi() - s.rsiPrev());
                }
                healthSum += (double) m.get("stock_health_score");
                switch (String.valueOf(m.get("signal"))) {
                    case "BUY" -> buy++;
                    case "SELL" -> sell++;
                    case "EARLY_BULLISH" -> eb++;
                    case "EARLY_BEARISH" -> ebear++;
                    default -> hold++;
                }
            }
            double pctAbove20 = round2(100.0 * above20 / n);
            double pctAbove50 = round2(100.0 * above50 / n);
            double sectorReturn = round2(retSum / n);
            double rel = round2(sectorReturn - indexReturn);
            double rsiChange = round2(rsiChangeSum / n);
            String phase = classifySector(pctAbove20, pctAbove50, rel, rsiChange, marketBearish);

            Map<String, Object> sr = new LinkedHashMap<>();
            sr.put("sector", e.getKey());
            sr.put("stocks", n);
            sr.put("sector_health_score", round2(healthSum / n));
            sr.put("sector_trend", phase);
            sr.put("relative_strength", rel);
            sr.put("sector_return_pct", sectorReturn);
            sr.put("pct_above_dma20", pctAbove20);
            sr.put("pct_above_dma50", pctAbove50);
            sr.put("avg_rsi_change", rsiChange);
            sr.put("buy", buy); sr.put("hold", hold); sr.put("sell", sell);
            sr.put("early_bullish", eb); sr.put("early_bearish", ebear);
            sr.put("bearish_participation_pct", round2(100.0 * (sell + ebear) / n));
            sectorRows.add(sr);
        }
        sectorRows.sort(Comparator.comparingDouble(m -> num(m.get("relative_strength"))));

        out.put("success", true);
        out.put("universe", "Nifty 500");
        out.put("scanned_stocks", rows.size());
        out.put("index_return_pct", indexReturn);
        // Straight from the Market Health Checkup, unmodified - the context that decides whether
        // a weakening sector reads as early or as confirmation.
        out.put("market_trend", marketTrend);
        out.put("market_context_available", healthOk);
        if (!healthOk) {
            out.put("market_context_note", "Market Health Score unavailable"
                + (health != null && health.get("message") != null ? ": " + health.get("message") : "")
                + " Sectors are classified as if the market were not bearish.");
        }
        out.put("market_health_score", health == null ? null : health.get("market_health_score"));
        out.put("market_status", health == null ? null : health.get("market_status"));
        out.put("sectors", sectorRows);
        out.put("segments", new ArrayList<>(segmentTotals.values()));
        out.put("stocks", rows);
        out.put("early_bullish_sectors", sectorRows.stream().filter(m -> "IMPROVING".equals(m.get("sector_trend"))).count());
        out.put("early_bearish_sectors", sectorRows.stream().filter(m -> "EARLY_WEAKNESS".equals(m.get("sector_trend"))).count());
        out.put("confirmed_bearish_sectors", sectorRows.stream().filter(m -> "BEARISH_CONFIRMATION".equals(m.get("sector_trend"))).count());
        out.put("early_bullish_stocks", rows.stream().filter(m -> "EARLY_BULLISH".equals(m.get("signal"))).count());
        out.put("early_bearish_stocks", rows.stream().filter(m -> "EARLY_BEARISH".equals(m.get("signal"))).count());
        out.put("confirmed_bullish_stocks", rows.stream().filter(m -> "BUY".equals(m.get("signal"))).count());
        out.put("confirmed_bearish_stocks", rows.stream().filter(m -> "SELL".equals(m.get("signal"))).count());
        out.put("generated_at", DateUtil.now());
        return out;
    }

    // ────────────────────────────────────────────────────────────────── helpers

    private static double d(Object o) { return o instanceof Number n ? n.doubleValue() : 0; }
    private static double num(Object o) { return o instanceof Number n ? n.doubleValue() : 0; }
    private static double round2(double v) { return Math.round(v * 100.0) / 100.0; }

    private static double avg(List<Double> xs, int n) {
        int k = Math.min(n, xs.size());
        if (k == 0) return 0;
        double s = 0;
        for (int i = 0; i < k; i++) s += xs.get(i);
        return s / k;
    }

    /** Mean high-low range over a window, used as a plain volatility reading. */
    private static double avgRange(List<Double> highs, List<Double> lows, int from, int to) {
        if (highs == null || lows == null || from >= highs.size()) return 0;
        double sum = 0; int n = 0;
        for (int i = from; i < Math.min(to, Math.min(highs.size(), lows.size())); i++) {
            double h = highs.get(i), l = lows.get(i);
            if (h > 0 && l > 0 && h >= l) { sum += (h - l); n++; }
        }
        return n == 0 ? 0 : round2(sum / n);
    }

    private static double max(List<Double> xs, int from, int to) {
        if (xs == null || from >= xs.size()) return 0;
        double m = 0;
        for (int i = from; i < Math.min(to, xs.size()); i++) m = Math.max(m, xs.get(i));
        return round2(m);
    }

    private static double min(List<Double> xs, int from, int to) {
        if (xs == null || from >= xs.size()) return 0;
        double m = Double.MAX_VALUE;
        for (int i = from; i < Math.min(to, xs.size()); i++) m = Math.min(m, xs.get(i));
        return m == Double.MAX_VALUE ? 0 : round2(m);
    }
}
