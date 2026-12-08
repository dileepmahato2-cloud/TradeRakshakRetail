package com.traderakshak.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The 09:30 entry end to end on stored candles, rolled back.
 *
 * <p>A VOLUME freeze on 2026-12-01 (a Tuesday) is entered on 2026-12-02. No 09:30 capture was
 * made for it, so the fallback must store the 09:15 hourly open flagged approx, the exit must be
 * the 2026-12-02 daily close, the 15:15 entry must survive untouched, and Yesterday Qualified
 * must compute Return % from those two prices. Heading into tomorrow (entryAt930 false) must
 * still price the same rows at 15:15.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {"spring.datasource.password=123456", "sync.enabled=false",
                                  "server.ssl.enabled=false", "volbreakout.entry930.enabled=false"})
class Entry930IT {

    @PersistenceContext EntityManager em;
    @Autowired StockTrackerService svc;
    @Autowired Entry930Service job;

    @Test
    @Transactional
    @SuppressWarnings("unchecked")
    void missedCaptureFallsBackToTheHourlyOpenAndSettlesAtTheClose() {
        String freeze = "2026-12-01", entryDay = "2026-12-02";
        assertEquals(entryDay, svc.nextTradingDayAfter(java.time.LocalDate.parse(freeze)));

        double open0915 = number("SELECT open FROM broker_market_candles WHERE symbol='RELIANCE' "
            + "AND candle_mode='INTRADAY' AND interval_minutes=60 AND candle_time='2026-12-02T09:15:00' "
            + "ORDER BY id DESC LIMIT 1");
        double close = number("SELECT close FROM broker_market_candles WHERE symbol='RELIANCE' "
            + "AND candle_mode='DAILY' AND trade_date='2026-12-02' ORDER BY id DESC LIMIT 1");

        em.createNativeQuery("INSERT INTO volbreakout_shortlist(user_id, institution_id, strategy_key, "
                + "trade_date, rank, symbol, entry_price, entry_price_source) VALUES "
                + "(1, 1, 'VOLUME', ?1, 1, 'RELIANCE', 1370.00, 'INTRADAY:15:15')")
            .setParameter(1, freeze).executeUpdate();

        job.settle("2026-12-08", LocalTime.of(10, 0));

        Object[] row = (Object[]) em.createNativeQuery("SELECT entry_price, entry_price_930, "
                + "entry_930_source, entry_930_approx, entry_date_930, exit_date, exit_price, "
                + "exit_price_source, entry_930_at FROM volbreakout_shortlist WHERE strategy_key='VOLUME' "
                + "AND trade_date=?1 AND symbol='RELIANCE'")
            .setParameter(1, freeze).getSingleResult();
        assertEquals(1370.0, ((Number) row[0]).doubleValue(), "the 15:15 entry is kept");
        assertEquals(open0915, ((Number) row[1]).doubleValue(), 0.001);
        assertEquals("HOURLY_0915_OPEN", row[2]);
        assertEquals(Boolean.TRUE, row[3]);
        assertEquals(entryDay, row[4]);
        assertEquals("2026-12-02 09:15:00", row[8]);
        assertEquals(entryDay, row[5]);
        assertEquals(close, ((Number) row[6]).doubleValue(), 0.001);
        assertEquals("DAILY_CLOSE:2026-12-02", row[7]);

        Map<String, Object> panel = svc.finalizedListFor(1L, 1L, "VOLUME", 1, freeze, true);
        Map<String, Object> r = ((List<Map<String, Object>>) panel.get("top10")).get(0);
        double expected = Math.round((close - open0915) / open0915 * 10000.0) / 100.0;
        System.out.printf("[Entry930IT] RELIANCE finalized %s: entry %s (09:15 open, approx) -> exit %s "
                + "(%s close) = %s%% | 15:15 entry was %s | avg %s over %s%n",
            freeze, r.get("entry_price"), r.get("exit_price"), entryDay, r.get("return_pct"),
            r.get("entry_price_1515"), panel.get("avg_return_pct"), panel.get("avg_count"));
        assertEquals("APPROX", r.get("entry_status"));
        assertEquals(Boolean.TRUE, r.get("entry_approx"));
        assertEquals(open0915, ((Number) r.get("entry_price")).doubleValue(), 0.001);
        assertEquals(1370.0, ((Number) r.get("entry_price_1515")).doubleValue());
        assertEquals("SETTLED", r.get("return_state"));
        assertEquals(expected, ((Number) r.get("return_pct")).doubleValue(), 0.001);
        assertEquals(expected, ((Number) panel.get("avg_return_pct")).doubleValue(), 0.001);
        assertEquals("NEXT_DAY_0930", panel.get("entry_basis"));

        // Heading into tomorrow is unchanged: same rows, 15:15 entry.
        Map<String, Object> prov = svc.finalizedListFor(1L, 1L, "VOLUME", 1, freeze, false);
        Map<String, Object> p = ((List<Map<String, Object>>) prov.get("top10")).get(0);
        assertEquals(1370.0, ((Number) p.get("entry_price")).doubleValue());
        assertNull(prov.get("entry_basis"));
    }

    @Test
    @Transactional
    @SuppressWarnings("unchecked")
    void beforeTheEntryDayEverythingIsPendingAndOutOfTheAverage() {
        // Frozen today: the entry is tomorrow's 09:30, so no entry and no return yet.
        String today = com.traderakshak.util.DateUtil.today();
        em.createNativeQuery("INSERT INTO volbreakout_shortlist(user_id, institution_id, strategy_key, "
                + "trade_date, rank, symbol, entry_price) VALUES (1, 1, 'VOLUME', ?1, 1, 'RELIANCE', 1370.00)")
            .setParameter(1, today).executeUpdate();
        Map<String, Object> panel = svc.finalizedListFor(1L, 1L, "VOLUME", 1, today, true);
        Map<String, Object> r = ((List<Map<String, Object>>) panel.get("top10")).get(0);
        assertEquals("PENDING", r.get("entry_status"));
        assertNull(r.get("entry_price"));
        assertNull(r.get("return_pct"));
        assertNull(r.get("exit_price"));
        assertNull(panel.get("avg_return_pct"));
        assertEquals(1, ((Number) panel.get("entry_pending_count")).intValue());
    }

    private double number(String sql) {
        return ((Number) em.createNativeQuery(sql).getSingleResult()).doubleValue();
    }
}
