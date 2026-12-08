package com.traderakshak.service;

import com.traderakshak.util.DateUtil;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Each RSI 45 bar averages the five its section finalized, which are picked by RS vs Nifty 500
 * (user's choice, 2026-12-07). The bar chart rebuilds past days on its own, so this compares the
 * two on every recent day.
 *
 * <p>A flat Nifty 500 series is inserted (and rolled back) so RS is measurable - the local
 * database has no index closes, and without them both sides silently fall back to volume ratio
 * and the test would prove nothing. Run on its own: a Spring context shared with another test
 * class may hold rebuilds cached before the insert.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {"spring.datasource.password=123456", "sync.enabled=false",
                                  "server.ssl.enabled=false"})
class RsBarBasketIT {

    @Autowired StockTrackerService svc;
    @PersistenceContext EntityManager em;

    @Test
    @Transactional
    @SuppressWarnings("unchecked")
    void barsUseTheFinalizedRsFive() {
        LocalDate today = LocalDate.parse(DateUtil.today());
        em.createNativeQuery("DELETE FROM index_data WHERE symbol='NIFTY500'").executeUpdate();
        for (LocalDate d = today.minusDays(200); !d.isAfter(today); d = d.plusDays(1)) {
            em.createNativeQuery("INSERT INTO index_data(symbol, index_name, trade_date, close, source) "
                + "VALUES ('NIFTY500','NIFTY 500',?1,1000,'TEST')").setParameter(1, d.toString())
                .executeUpdate();
        }
        String from = today.minusDays(24).toString();
        String to = today.minusDays(1).toString();
        int compared = 0, cutExercised = 0, orderMattered = 0;
        List<String> mismatches = new ArrayList<>();
        for (String strategy : List.of("STOCH", "VOLUME")) {
            boolean stoch = "STOCH".equals(strategy);
            Map<String, Object> rs = svc.getReconstructedTrend(1L, 1L, from, to, null, null, null,
                false, true, false, false, true, true, 5, true, true, stoch, true, true, 0.0, 1, true);
            Map<String, Object> ratio = svc.getReconstructedTrend(1L, 1L, from, to, null, null, null,
                false, true, false, false, true, true, 5, true, true, stoch, true, true, 0.0, 1, false);
            Map<String, Set<String>> ratioByDay = new HashMap<>();
            for (Map<String, Object> d : (List<Map<String, Object>>) ratio.get("days")) {
                ratioByDay.put(String.valueOf(d.get("date")), syms(d.get("symbols")));
            }
            for (Map<String, Object> d : (List<Map<String, Object>>) rs.get("days")) {
                String day = String.valueOf(d.get("date"));
                Set<String> bar = syms(d.get("symbols"));
                Map<String, Object> panel = svc.finalizedListFor(1L, 1L, strategy, 1, day);
                Set<String> five = new TreeSet<>();
                for (Map<String, Object> r : (List<Map<String, Object>>) panel.get("top10")) {
                    five.add(String.valueOf(r.get("symbol")).toUpperCase());
                }
                Object q = panel.get("qualifying_count");
                boolean cut = q instanceof Number n && n.intValue() > 5;
                boolean differs = !bar.equals(ratioByDay.getOrDefault(day, Set.of()));
                System.out.println("RSBASKET " + strategy + " " + day + " qualifying=" + q
                    + " rs_status=" + panel.get("rs_status") + " panel=" + five + " bar=" + bar
                    + (differs ? " (ratio order would pick " + ratioByDay.get(day) + ")" : ""));
                if (!five.equals(bar)) mismatches.add(strategy + " " + day + " panel=" + five
                    + " bar=" + bar + " ratioBar=" + ratioByDay.get(day));
                compared++;
                if (cut) cutExercised++;
                if (differs) orderMattered++;
            }
        }
        System.out.println("RSBASKET compared=" + compared + " cut=" + cutExercised
            + " rsChangedTheFive=" + orderMattered);
        mismatches.forEach(m -> System.out.println("RSMISMATCH " + m));
        assertTrue(mismatches.isEmpty(), mismatches.size() + " day(s) differ");
        Assumptions.assumeTrue(cutExercised > 0, "no day had more than five qualifiers");
        assertTrue(orderMattered > 0, "RS never changed a basket - the test did not exercise RS");
    }

    private static Set<String> syms(Object o) {
        Set<String> out = new TreeSet<>();
        if (o instanceof List<?> l) for (Object x : l) out.add(String.valueOf(x).toUpperCase());
        return out;
    }
}
