package com.traderakshak.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-12-08 on the server: both RSI 45 strategies froze PACEDIGITK at 15:15, the second insert
 * hit ux_volbreak_day_symbol (re-created on every boot by SymbolSchemaGuard after V70 dropped
 * it), and the day's freeze was lost for both. After start-up - Flyway and the guard have both
 * run by the time this test executes - the per-day index must be gone and the same stock must be
 * storable once per strategy, but still only once within a strategy. Rolled back.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {"spring.datasource.password=123456", "sync.enabled=false",
                                  "server.ssl.enabled=false"})
class ShortlistPerStrategyIT {

    @PersistenceContext EntityManager em;

    @Test
    @Transactional
    void sameStockSameDayStoresOncePerStrategy() {
        List<?> old = em.createNativeQuery(
            "SELECT 1 FROM pg_indexes WHERE indexname = 'ux_volbreak_day_symbol'").getResultList();
        assertTrue(old.isEmpty(), "ux_volbreak_day_symbol is back - the start-up guard re-created it");

        String day = "2099-01-01";
        for (String key : new String[]{"STOCH", "VOLUME"}) {
            int n = em.createNativeQuery("INSERT INTO volbreakout_shortlist(user_id, institution_id, "
                    + "strategy_key, trade_date, rank, symbol) VALUES (1, 1, ?1, ?2, 1, 'PACEDIGITK') "
                    + "ON CONFLICT (user_id,institution_id,strategy_key,trade_date,symbol) DO NOTHING")
                .setParameter(1, key).setParameter(2, day).executeUpdate();
            assertEquals(1, n, key + " row was not stored");
        }
        int again = em.createNativeQuery("INSERT INTO volbreakout_shortlist(user_id, institution_id, "
                + "strategy_key, trade_date, rank, symbol) VALUES (1, 1, 'STOCH', ?1, 1, 'PACEDIGITK') "
                + "ON CONFLICT (user_id,institution_id,strategy_key,trade_date,symbol) DO NOTHING")
            .setParameter(1, day).executeUpdate();
        assertEquals(0, again, "a strategy's frozen row must stay immutable");
    }
}
