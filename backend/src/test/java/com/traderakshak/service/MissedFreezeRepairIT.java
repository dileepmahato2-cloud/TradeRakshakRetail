package com.traderakshak.service;

import com.traderakshak.util.DateUtil;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A session whose 15:15 freeze was never stored (2026-12-08 on the server): the next morning the
 * rebuilt list must be stored, labelled STORED_LATE, with the same five in the same order the
 * panel showed as RECONSTRUCTED - so the 09:30 entry has rows to price.
 *
 * <p>Runs against the LOCAL database with Flyway off. It writes the late freeze for the newest
 * stored session that has none, and deletes exactly those rows afterwards.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {"spring.datasource.password=123456", "sync.enabled=false",
                                  "server.ssl.enabled=false", "volbreakout.entry930.enabled=false",
                                  "spring.flyway.enabled=false"})
class MissedFreezeRepairIT {

    @PersistenceContext EntityManager em;
    @Autowired StockTrackerService svc;
    @Autowired Entry930Service job;
    @Autowired PlatformTransactionManager tm;

    @Test
    @SuppressWarnings("unchecked")
    void missedFreezeIsStoredLateAndThenPricedAt0930() {
        String day = String.valueOf(em.createNativeQuery(
            "SELECT MAX(trade_date) FROM broker_market_candles WHERE candle_mode = 'DAILY'").getSingleResult());
        long already = ((Number) em.createNativeQuery(
            "SELECT COUNT(*) FROM volbreakout_shortlist WHERE user_id = 1 AND institution_id = 1 "
          + "AND strategy_key = 'VOLUME' AND trade_date = :d").setParameter("d", day).getSingleResult()).longValue();
        org.junit.jupiter.api.Assumptions.assumeTrue(already == 0, "a freeze is already stored for " + day);

        Map<String, Object> before = svc.finalizedListFor(1L, 1L, "VOLUME", 1, day, true);
        List<Map<String, Object>> rowsBefore = (List<Map<String, Object>>) before.get("top10");
        System.out.println("BEFORE source=" + before.get("source") + " rows=" + symbols(rowsBefore)
            + " entries=" + rowsBefore.stream().map(r -> r.get("entry_price")).toList());
        assertEquals("RECONSTRUCTED", before.get("source"));

        String started = DateUtil.now();
        try {
            int n = svc.storeMissedFreeze(1L, 1L, "VOLUME", day);
            System.out.println("STORED " + n + " row(s) for " + day);
            assertEquals(rowsBefore.size(), n);
            assertEquals(0, svc.storeMissedFreeze(1L, 1L, "VOLUME", day), "a second call stores nothing");

            Map<String, Object> after = svc.finalizedListFor(1L, 1L, "VOLUME", 1, day, true);
            List<Map<String, Object>> rowsAfter = (List<Map<String, Object>>) after.get("top10");
            System.out.println("AFTER  source=" + after.get("source") + " rows=" + symbols(rowsAfter)
                + " finalized_at=" + after.get("finalized_at"));
            assertEquals("STORED_LATE", after.get("source"));
            assertEquals(symbols(rowsBefore), symbols(rowsAfter), "same five, same order");

            // The 09:30 job can now write to these rows: for a past entry day its fallback is the
            // 09:15 hourly open (approx), exactly what an on-time freeze would have got.
            job.settle(DateUtil.today(), LocalTime.now(DateUtil.IST));
            List<Object[]> e = em.createNativeQuery(
                "SELECT symbol, entry_date_930, entry_price_930, entry_930_source FROM volbreakout_shortlist "
              + "WHERE strategy_key = 'VOLUME' AND trade_date = :d ORDER BY rank").setParameter("d", day).getResultList();
            for (Object[] r : e) System.out.println("ENTRY930 " + r[0] + " " + r[1] + " " + r[2] + " " + r[3]);
            String entryDay = svc.nextTradingDayAfter(LocalDate.parse(day));
            long hourly = ((Number) em.createNativeQuery(
                "SELECT COUNT(*) FROM broker_market_candles WHERE UPPER(COALESCE(candle_mode,''))='INTRADAY' "
              + "AND interval_minutes = 60 AND trade_date = :d").setParameter("d", entryDay).getSingleResult()).longValue();
            System.out.println("entry day " + entryDay + " hourly bars stored: " + hourly);
        } finally {
            Integer del = new TransactionTemplate(tm).execute(s -> em.createNativeQuery(
                "DELETE FROM volbreakout_shortlist WHERE user_id = 1 AND institution_id = 1 "
              + "AND trade_date = :d AND finalized_at >= :t")
                .setParameter("d", day).setParameter("t", started).executeUpdate());
            System.out.println("CLEANUP deleted " + del + " test row(s)");
        }
    }

    private static List<String> symbols(List<Map<String, Object>> rows) {
        return rows.stream().map(r -> String.valueOf(r.get("symbol"))).toList();
    }
}
