package com.traderakshak.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The live bar write against the real database: index bars land in broker_index_candles with
 * volume NULL (not 0), stock bars land in broker_market_candles exactly as before, and the
 * index daily fold builds a daily bar from them.
 *
 * <p>Uses a date far in the future and security ids no instrument has, and the test
 * transaction is rolled back, so nothing is left behind.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
    "spring.datasource.password=123456",
    "sync.enabled=false",
    "server.ssl.enabled=false"
})
class LiveIndexCandleWriteIT {

    private static final String DAY = "2099-01-05";

    @Autowired LiveCandleAggregator aggregator;
    @PersistenceContext EntityManager em;

    @Test
    @Transactional
    void indexBarsAreStoredApartWithNoVolume() {
        LocalDateTime b1 = LocalDateTime.parse(DAY + "T09:15:00");
        LocalDateTime b2 = LocalDateTime.parse(DAY + "T10:15:00");
        aggregator.writeBarForTest("TESTINDEX", "990013", "IDX_I", b1, 24000, 0, 0);
        aggregator.writeBarForTest("TESTINDEX", "990013", "IDX_I", b2, 24100, 0, 0);
        aggregator.writeBarForTest("TESTSTOCK", "990014", "NSE_EQ", b1, 100, 1234, 5678);

        @SuppressWarnings("unchecked")
        List<Object[]> ix = em.createNativeQuery(
            "SELECT segment, instrument_type, volume, total_volume, close FROM broker_index_candles "
          + "WHERE broker_security_id = '990013' AND trade_date = ?1 AND candle_mode = 'INTRADAY' ORDER BY candle_time")
            .setParameter(1, DAY).getResultList();
        assertEquals(2, ix.size(), "both hourly index bars stored");
        assertEquals("INDEX", ix.get(0)[0]);
        assertEquals("INDEX", ix.get(0)[1]);
        assertNull(ix.get(0)[2], "index volume is unmeasured, so NULL - never 0");
        assertNull(ix.get(0)[3]);

        Number leaked = (Number) em.createNativeQuery(
            "SELECT count(*) FROM broker_market_candles WHERE broker_security_id = '990013'").getSingleResult();
        assertEquals(0, leaked.intValue(), "no index row in the stock candle table");

        Object[] stock = (Object[]) em.createNativeQuery(
            "SELECT segment, volume, total_volume FROM broker_market_candles "
          + "WHERE broker_security_id = '990014' AND trade_date = ?1").setParameter(1, DAY).getSingleResult();
        assertEquals("EQUITY", stock[0]);
        assertEquals(1234.0, ((Number) stock[1]).doubleValue(), 0.001, "stock volume unchanged");
        assertEquals(5678.0, ((Number) stock[2]).doubleValue(), 0.001);

        assertTrue(aggregator.writeIndexDailyCandlesFor(DAY) >= 1, "index daily fold writes a bar");
        Object[] daily = (Object[]) em.createNativeQuery(
            "SELECT open, close, volume FROM broker_index_candles "
          + "WHERE broker_security_id = '990013' AND candle_mode = 'DAILY' AND trade_date = ?1")
            .setParameter(1, DAY).getSingleResult();
        assertEquals(24000.0, ((Number) daily[0]).doubleValue(), 0.001);
        assertEquals(24100.0, ((Number) daily[1]).doubleValue(), 0.001);
        assertNull(daily[2], "daily index volume stays NULL");
    }
}
