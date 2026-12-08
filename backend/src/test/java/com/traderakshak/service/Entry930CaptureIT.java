package com.traderakshak.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doReturn;

/**
 * The 09:30 capture with the broker answer stubbed: the job picks the rows whose entry day is
 * today, stores ONE price per stock with its time, never overwrites it, and a later fallback
 * pass leaves a captured price alone. Rolled back.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {"spring.datasource.password=123456", "sync.enabled=false",
                                  "server.ssl.enabled=false", "volbreakout.entry930.enabled=false"})
class Entry930CaptureIT {

    @PersistenceContext EntityManager em;
    @SpyBean StockTrackerService svc;
    @Autowired Entry930Service job;

    @Test
    @Transactional
    void capturesOncePerStockOnTheEntryDay() {
        // Friday 2026-11-27 -> entered Monday 2026-11-30 (weekend skipped).
        assertEquals("2026-11-30", svc.nextTradingDayAfter(java.time.LocalDate.parse("2026-11-27")));
        em.createNativeQuery("INSERT INTO volbreakout_shortlist(user_id, institution_id, strategy_key, "
                + "trade_date, rank, symbol, entry_price) VALUES "
                + "(1, 1, 'VOLUME', '2026-11-27', 1, 'RELIANCE', 1380.00), "
                + "(1, 1, 'VOLUME', '2026-11-27', 2, 'TCS', 2600.00), "
                + "(1, 1, 'STOCH',  '2026-11-27', 1, 'INFY', 1500.00)")
            .executeUpdate();
        doReturn(Map.of("RELIANCE", 1384.55)).when(svc).liveLtpForEntry(anyList(), anyLong(), anyLong());

        assertEquals(1, job.captureAt930("2026-11-30"), "RELIANCE priced, TCS had no quote");
        doReturn(Map.of("RELIANCE", 1999.0, "TCS", 2611.0)).when(svc).liveLtpForEntry(anyList(), anyLong(), anyLong());
        assertEquals(1, job.captureAt930("2026-11-30"), "only TCS is still open; RELIANCE is not re-read");

        Object[] rel = row("RELIANCE", "VOLUME");
        assertEquals(1384.55, ((Number) rel[0]).doubleValue(), 0.001, "first capture is kept");
        assertEquals("LTP_0930", rel[1]);
        assertEquals(Boolean.FALSE, rel[2]);
        assertEquals("2026-11-30", rel[3]);
        assertNotNull(rel[4], "capture time stored");
        assertEquals(1380.0, ((Number) rel[5]).doubleValue(), "15:15 entry untouched");
        assertNull(row("INFY", "STOCH")[0], "STOCH keeps its 15:15 entry - not in the strategy list");

        // A later fallback pass must not replace a captured price with the hourly open.
        job.settle("2026-11-30", LocalTime.of(11, 0));
        assertEquals(1384.55, ((Number) row("RELIANCE", "VOLUME")[0]).doubleValue(), 0.001);
        assertEquals(Boolean.FALSE, row("TCS", "VOLUME")[2]);
    }

    private Object[] row(String symbol, String strategy) {
        return (Object[]) em.createNativeQuery("SELECT entry_price_930, entry_930_source, "
                + "entry_930_approx, entry_date_930, entry_930_at, entry_price FROM volbreakout_shortlist "
                + "WHERE trade_date='2026-11-27' AND symbol=?1 AND strategy_key=?2")
            .setParameter(1, symbol).setParameter(2, strategy).getSingleResult();
    }
}
