package com.traderakshak.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Futures and options records and the equity curve, against the LOCAL database, for a user id
 * that does not exist (990077). The contract closes are written by the test itself, so no broker
 * is called. Everything the test writes is deleted at the end.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {"spring.datasource.password=123456", "sync.enabled=false",
                                  "server.ssl.enabled=false", "volbreakout.entry930.enabled=false",
                                  "spring.flyway.enabled=false"})
class EquityCurveIT {

    static final long UID = 990077L;
    static final String FUT = "FNO:RELIANCE|2026-12-29|FUT|";
    static final String OPT = "FNO:RELIANCE|2026-12-03|CE|1400";

    @PersistenceContext EntityManager em;
    @Autowired TradeJournalService journal;
    @Autowired EquityCurveService curve;
    @Autowired TransactionTemplate tx;

    @Test
    @SuppressWarnings("unchecked")
    void futuresAndOptionsFlowIntoTheCurve() {
        cleanup();
        try {
            // The contracts' daily closes, as the Backfill broker would have stored them.
            mark(FUT, Map.of("2026-11-25", 1375.0, "2026-11-26", 1398.0, "2026-11-27", 1385.0,
                             "2026-11-30", 1386.0, "2026-12-01", 1371.0, "2026-12-02", 1350.0));
            mark(OPT, Map.of("2026-11-26", 20.0, "2026-11-27", 14.0, "2026-11-30", 12.0,
                             "2026-12-01", 6.0, "2026-12-02", 2.0, "2026-12-03", 0.5));

            // 1. A short future, recorded open.
            Map<String, Object> f = journal.saveManual(UID, 1L, "it", req(
                "tradeType", "MANUAL", "segment", "FUTURES", "side", "SELL", "symbol", "RELIANCE",
                "expiry", "2026-12-29", "lots", 1, "lotSize", 500, "entryDate", "2026-11-25",
                "entryPrice", 1380, "notes", "IT future"));
            assertEquals(true, f.get("success"), String.valueOf(f));
            assertEquals(500, f.get("quantity"));
            assertEquals("RELIANCE 29DEC FUT", f.get("instrument"));

            // 2. A bought call, left open past its expiry: it must settle at the close (OTM -> 0).
            Map<String, Object> o = journal.saveManual(UID, 1L, "it", req(
                "tradeType", "MANUAL", "segment", "OPTIONS", "side", "BUY", "symbol", "RELIANCE",
                "optionType", "CE", "strike", 1400, "expiry", "2026-12-03", "lots", 1, "lotSize", 500,
                "entryDate", "2026-11-26", "entryPrice", 20, "notes", "IT option"));
            assertEquals(true, o.get("success"), String.valueOf(o));

            // 3. An equity trade, closed, with charges typed on the form.
            Map<String, Object> e = journal.saveManual(UID, 1L, "it", req(
                "tradeType", "MANUAL", "segment", "EQUITY", "side", "BUY", "symbol", "RELIANCE",
                "quantity", 10, "entryDate", "2026-11-25", "entryPrice", 1370, "exitDate", "2026-12-04",
                "exitPrice", 1341.6, "charges", 30, "notes", "IT equity"));
            assertEquals(true, e.get("success"), String.valueOf(e));
            assertEquals(-314.0, e.get("netPnl"));            // (1341.6 - 1370) x 10 - 30

            Object[] opt = (Object[]) em.createNativeQuery(
                "SELECT position_status, sell_price, net_profit_loss, executed_at, brokerage_charges FROM trading_journal "
              + "WHERE user_id=?1 AND segment='OPTIONS'").setParameter(1, UID).getSingleResult();
            System.out.println("OPTION after expiry " + Arrays.toString(opt));
            assertEquals("EXPIRED", opt[0]);
            assertEquals(0.0, ((Number) opt[1]).doubleValue());
            double optNet = ((Number) opt[2]).doubleValue();
            assertEquals(-10000.0 - ((Number) opt[4]).doubleValue(), optNet, 0.01);   // the whole premium, plus charges

            // Close the future on 2 Dec at 1350.
            long futId = ((Number) em.createNativeQuery(
                "SELECT id FROM trading_journal WHERE user_id=?1 AND segment='FUTURES'").setParameter(1, UID)
                .getSingleResult()).longValue();
            Map<String, Object> c = journal.closeManual(UID, futId, 1350, "2026-12-02", "");
            assertEquals(true, c.get("success"), String.valueOf(c));
            double futNet = ((Number) c.get("netPnl")).doubleValue();
            // Gross 30 x 500 = 15000; charges are mostly STT on the sell leg (0.05% of 6.9 lakh = 345).
            assertTrue(futNet > 14_400 && futNet < 15_000, "short future gains 30 x 500 less charges: " + futNet);

            // The curve: Manual, all segments, total.
            Map<String, Object> all = curve.getEquityCurve(UID, List.of("MANUAL"), List.of("ALL"), "TOTAL", "ALL");
            List<Map<String, Object>> pts = (List<Map<String, Object>>) all.get("points");
            for (var p : pts) System.out.println("  " + p);
            Map<String, Object> last = pts.get(pts.size() - 1);
            double expected = Math.round((futNet + optNet - 314.0) * 100) / 100.0;
            assertEquals(expected, ((Number) last.get("value")).doubleValue(), 0.01, "final total = sum of the three nets");
            assertEquals("2026-11-25", pts.get(0).get("date"));
            assertFalse(pts.stream().anyMatch(p -> "2026-11-28".equals(p.get("date"))), "weekends are skipped");

            // 26 Nov: the short future is open at 1398 (a loss), the call at 20 (flat but for charges).
            Map<String, Object> nov26 = pts.stream().filter(p -> "2026-11-26".equals(p.get("date"))).findFirst().orElseThrow();
            Map<String, Double> seg26 = (Map<String, Double>) nov26.get("segments");
            assertTrue(seg26.get("FUTURES") < -9000, "future marked at its own close: " + seg26);

            Map<String, Object> stats = (Map<String, Object>) all.get("stats");
            assertEquals(expected, ((Number) stats.get("realised")).doubleValue(), 0.01);
            assertEquals(0, stats.get("openTrades"));

            // Filters: Paper is empty; Options alone is the option's net.
            Map<String, Object> paper = curve.getEquityCurve(UID, List.of("PAPER"), List.of("ALL"), "TOTAL", "ALL");
            assertTrue(((List<?>) paper.get("points")).isEmpty());
            Map<String, Object> options = curve.getEquityCurve(UID, List.of("MANUAL"), List.of("OPTIONS"), "REALISED", "ALL");
            List<Map<String, Object>> op = (List<Map<String, Object>>) options.get("points");
            assertEquals(optNet, ((Number) op.get(op.size() - 1).get("value")).doubleValue(), 0.01);
            Map<String, Object> strip = (Map<String, Object>) options.get("segmentBreakdown");
            assertEquals(false, ((Map<String, Object>) strip.get("EQUITY")).get("selected"));

            // The live point and the history agree: rebuilding everything gives the same last value.
            curve.rebuild(UID, null);
            Map<String, Object> again = curve.getEquityCurve(UID, List.of("MANUAL"), List.of("ALL"), "TOTAL", "ALL");
            List<Map<String, Object>> pts2 = (List<Map<String, Object>>) again.get("points");
            assertEquals(last.get("value"), pts2.get(pts2.size() - 1).get("value"));

            // Delete the equity trade: the curve follows immediately.
            long eqId = ((Number) em.createNativeQuery(
                "SELECT id FROM trading_journal WHERE user_id=?1 AND segment='EQUITY'").setParameter(1, UID)
                .getSingleResult()).longValue();
            assertEquals(true, journal.deleteManual(UID, eqId).get("success"));
            Map<String, Object> after = curve.getEquityCurve(UID, List.of("MANUAL"), List.of("ALL"), "TOTAL", "ALL");
            List<Map<String, Object>> pts3 = (List<Map<String, Object>>) after.get("points");
            assertEquals(Math.round((futNet + optNet) * 100) / 100.0,
                ((Number) pts3.get(pts3.size() - 1).get("value")).doubleValue(), 0.01);
            System.out.println("FOOTNOTE " + after.get("footnote"));
        } finally {
            cleanup();
        }
    }

    /**
     * Every kind of trade at once - typed equity, futures, options and paper, plus real orders from
     * the Trading page and from Sync with Broker - and the curve's last point equals the journal's
     * own total. Orders that never filled and a paper order's second record must not count.
     */
    @Test
    @SuppressWarnings("unchecked")
    void theCurveHoldsEveryTradeTypeAndMatchesTheJournalTotal() throws Exception {
        cleanup();
        try {
            closed("MANUAL", "EQUITY", "BUY", 1370, 1341.6, "quantity", 10);
            closed("MANUAL", "FUTURES", "SELL", 1380, 1350, "lots", 2, "lotSize", 500, "expiry", "2026-12-29");
            closed("MANUAL", "OPTIONS", "BUY", 20, 26, "lots", 3, "lotSize", 500, "expiry", "2026-12-29", "optionType", "PE", "strike", 1300);
            closed("PAPER", "EQUITY", "BUY", 1300, 1360, "quantity", 5);
            closed("PAPER", "FUTURES", "BUY", 1300, 1310, "lots", 1, "lotSize", 500, "expiry", "2026-12-29");

            // Real orders: a share bought in two orders and sold in one; one placed but never filled.
            order("REAL", 0, "x", "BUY", 100, 0, 10, 10, "FILLED", "2026-11-25 10:00:00", "EQUITY", "EQ", null, null, 5);
            order("REAL", 0, "x", "BUY", 110, 0, 10, 10, "FILLED", "2026-11-26 10:00:00", "EQUITY", "EQ", null, null, 5);
            order("REAL", 0, "x", "SELL", 0, 120, 20, 20, "FILLED", "2026-12-02 11:00:00", "EQUITY", "EQ", null, null, 12);
            order("REAL", 0, "x", "BUY", 500, 0, 10, 0, "PLACED", "2026-12-02 11:00:00", "EQUITY", "EQ", null, null, 9);
            order("REAL", 0, "x", "BUY", 500, 0, 10, 0, "REJECTED", "2026-12-02 11:00:00", "EQUITY", "EQ", null, null, 9);
            // A paper order's own journal row: the position itself lives in paper_trades.
            order("PAPER", 0, "x", "BUY", 700, 0, 10, 0, "PLACED", "2026-12-02 11:00:00", "EQUITY", "EQ", null, null, 9);
            // Synced from the broker: one lot of 500 of a put, bought and sold.
            order("REAL", 1, "broker_import", "BUY", 15, 0, 500, 500, "FILLED", "2026-12-01 10:15:00", "OPTIONS", "PE", "2026-12-29", 1300.0, 30);
            order("REAL", 1, "broker_import", "SELL", 0, 18, 500, 500, "FILLED", "2026-12-03 10:15:00", "OPTIONS", "PE", "2026-12-29", 1300.0, 40);

            Map<String, Object> list = journal.list(UID, "", "", "", "", "", "", "", 2000);
            Map<String, Object> a = (Map<String, Object>) list.get("analytics");
            Map<String, Object> all = curve.getEquityCurve(UID, List.of("ALL"), List.of("ALL"), "TOTAL", "ALL");
            Map<String, Map<String, Object>> strip = (Map<String, Map<String, Object>>) all.get("segmentBreakdown");
            System.out.println("ALL TYPES latest=" + all.get("latest") + " journal total=" + a.get("totalPnl") + " " + strip);

            assertEquals(((Number) a.get("totalPnl")).doubleValue(), ((Number) all.get("latest")).doubleValue(), 0.01,
                "the curve's last point is the journal's total");
            assertEquals(0, ((Number) a.get("openTrades")).intValue());

            double orders = 20 * 10 + 10 * 10 - 5 - 5 - 12;             // 100->120 and 110->120, less charges
            double synced = 3 * 500 - 30 - 40;
            assertEquals(net("MANUAL", "EQUITY") + orders, value(strip, "EQUITY"), 0.01);
            assertEquals(net("MANUAL", "FUTURES"), value(strip, "FUTURES"), 0.01);
            assertEquals(net("MANUAL", "OPTIONS") + synced, value(strip, "OPTIONS"), 0.01);
            assertEquals(net("PAPER", "EQUITY") + net("PAPER", "FUTURES"), value(strip, "PAPER"), 0.01);
            assertTrue(value(strip, "FUTURES") > 29_000 && value(strip, "FUTURES") < 30_000, "30 points x 2 lots x 500");

            // Each filter on its own, and the four together, add up to All.
            double sum = 0;
            for (String c : JournalPnl.CATEGORIES) {
                boolean paper = c.equals("PAPER");
                Object v = curve.getEquityCurve(UID, List.of(paper ? "PAPER" : "MANUAL"), List.of(paper ? "ALL" : c), "TOTAL", "ALL").get("latest");
                assertEquals(value(strip, c), ((Number) v).doubleValue(), 0.01, c);
                sum += ((Number) v).doubleValue();
            }
            assertEquals(((Number) all.get("latest")).doubleValue(), sum, 0.02);

            // The closing order carries the result and its dates; the trade reference is still served.
            Map<String, Object> sale = ((List<Map<String, Object>>) list.get("rows")).stream()
                .filter(r -> "SELL".equals(r.get("tradeType")) && "EQUITY".equals(r.get("segment")) && Boolean.TRUE.equals(r.get("orderRow")))
                .findFirst().orElseThrow();
            assertEquals(orders, ((Number) sale.get("netPnl")).doubleValue(), 0.01);
            assertEquals("2026-11-25", sale.get("entryDate"));
            assertEquals("2026-12-02", sale.get("exitDate"));
            assertEquals(105.0, ((Number) sale.get("entryPrice")).doubleValue(), 0.01);
            assertTrue(((List<Map<String, Object>>) list.get("rows")).stream().allMatch(r -> !String.valueOf(r.get("tradeRef")).isBlank()));
        } finally {
            cleanup();
        }
    }

    /** Closing an open position stores the exit date that was entered, and the list shows it. */
    @Test
    @SuppressWarnings("unchecked")
    void theExitDateEnteredOnCloseIsStored() {
        cleanup();
        try {
            assertEquals(true, journal.saveManual(UID, 1L, "it", req("tradeType", "MANUAL", "segment", "EQUITY", "side", "BUY",
                "symbol", "RELIANCE", "quantity", 10, "entryDate", "2026-11-25", "entryPrice", 1370, "notes", "IT")).get("success"));
            long id = ((Number) em.createNativeQuery("SELECT id FROM trading_journal WHERE user_id=?1").setParameter(1, UID).getSingleResult()).longValue();
            Map<String, Object> row = ((List<Map<String, Object>>) journal.list(UID, "", "", "", "", "", "", "", 10).get("rows")).get(0);
            assertNull(row.get("exitDate"), "open: no exit date");
            assertEquals(false, journal.closeManual(UID, id, 1400, "2026-11-20", "").get("success"), "before the entry date");
            assertEquals(true, journal.closeManual(UID, id, 1400, "2026-12-03", "").get("success"));
            assertEquals("2026-12-03", String.valueOf(em.createNativeQuery("SELECT SUBSTRING(executed_at,1,10) FROM trading_journal WHERE id=?1")
                .setParameter(1, id).getSingleResult()));
            row = ((List<Map<String, Object>>) journal.list(UID, "", "", "", "", "", "", "", 10).get("rows")).get(0);
            assertEquals("2026-12-03", row.get("exitDate"));
            assertFalse(String.valueOf(em.createNativeQuery("SELECT trade_ref FROM trading_journal WHERE id=?1").setParameter(1, id)
                .getSingleResult()).isBlank());
        } finally {
            cleanup();
        }
    }

    private void closed(String type, String segment, String side, double entry, double exit, Object... more) {
        Map<String, Object> m = req("tradeType", type, "segment", segment, "side", side, "symbol", "RELIANCE", "entryDate", "2026-11-25",
            "entryPrice", entry, "exitDate", "2026-12-02", "exitPrice", exit, "notes", "IT " + type + " " + segment);
        m.putAll(req(more));
        Map<String, Object> r = journal.saveManual(UID, 1L, "it", m);
        assertEquals(true, r.get("success"), String.valueOf(r));
    }

    private void order(String mode, int manual, String strategy, String type, double buy, double sell, int qty, int filled, String status,
                       String at, String segment, String instrument, String expiry, Double strike, double charges) {
        tx.executeWithoutResult(s -> em.createNativeQuery(
            "INSERT INTO trading_journal(trade_ref,user_id,institution_id,strategy_key,strategy_name,trading_mode,trade_type,symbol,quantity,"
          + "buy_price,sell_price,brokerage_charges,trade_status,filled_qty,is_manual,signal_at,executed_at,created_at,updated_at,segment,"
          + "instrument_type,expiry_date,strike,lot_size) VALUES('IT-'||?1||'-'||?16||?4||?5,?2,1,?3,?3,?1,?4,'RELIANCE',?5,?6,?7,?8,?9,?10,?11,?12,"
          + "CASE WHEN ?10 > 0 THEN ?12 END,?12,?12,?13,?14,CAST(?15 AS TEXT),CAST(?16 AS DOUBLE PRECISION),1)")
            .setParameter(1, mode).setParameter(2, UID).setParameter(3, strategy).setParameter(4, type).setParameter(5, qty)
            .setParameter(6, buy).setParameter(7, sell).setParameter(8, charges).setParameter(9, status).setParameter(10, filled)
            .setParameter(11, manual).setParameter(12, at).setParameter(13, segment).setParameter(14, instrument)
            .setParameter(15, expiry).setParameter(16, strike == null ? "0" : String.valueOf(strike)).executeUpdate());
    }

    private double net(String type, String segment) {
        return ((Number) em.createNativeQuery("SELECT COALESCE(SUM(net_profit_loss),0) FROM trading_journal WHERE user_id=?1 AND segment=?2 "
            + "AND trading_mode=?3 AND strategy_key='manual'").setParameter(1, UID).setParameter(2, segment)
            .setParameter(3, "PAPER".equals(type) ? "PAPER" : "REAL").getSingleResult()).doubleValue();
    }

    private static double value(Map<String, Map<String, Object>> strip, String category) {
        return ((Number) strip.get(category).get("value")).doubleValue();
    }

    private static Map<String, Object> req(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    private void mark(String key, Map<String, Double> closes) {
        tx.executeWithoutResult(s -> closes.forEach((d, p) -> em.createNativeQuery(
            "INSERT INTO journal_mark_prices(instrument_key,trade_date,price,source,updated_at) VALUES(?1,?2,?3,'CLOSE','it') "
          + "ON CONFLICT (instrument_key,trade_date) DO UPDATE SET price=EXCLUDED.price, source='CLOSE'")
            .setParameter(1, key).setParameter(2, d).setParameter(3, p).executeUpdate()));
    }

    private void cleanup() {
        tx.executeWithoutResult(s -> {
            em.createNativeQuery("DELETE FROM trading_journal WHERE user_id=?1").setParameter(1, UID).executeUpdate();
            em.createNativeQuery("DELETE FROM journal_pnl_snapshot WHERE user_id=?1").setParameter(1, UID).executeUpdate();
            em.createNativeQuery("DELETE FROM journal_pnl_state WHERE user_id=?1").setParameter(1, UID).executeUpdate();
            em.createNativeQuery("DELETE FROM journal_mark_prices WHERE instrument_key IN (?1, ?2)")
                .setParameter(1, FUT).setParameter(2, OPT).executeUpdate();
        });
    }
}
