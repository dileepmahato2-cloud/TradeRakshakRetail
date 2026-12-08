package com.traderakshak.service;

import com.traderakshak.util.DateUtil;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import java.util.Map;
import java.util.function.Supplier;

/**
 * Times each call the two RSI 45 sections make on load and on Refresh, cold then warm.
 * Diagnostic only: it asserts nothing, it prints.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {"spring.datasource.password=123456", "sync.enabled=false",
                                  "server.ssl.enabled=false"})
class Rsi45TimingIT {

    @Autowired StockTrackerService svc;

    private void time(String label, Supplier<Object> call) {
        for (int i = 1; i <= 2; i++) {
            long t = System.nanoTime();
            Object r = call.get();
            long ms = (System.nanoTime() - t) / 1_000_000;
            String size = r instanceof java.util.Map<?, ?> m && m.get("top10") instanceof java.util.List<?> l
                ? " rows=" + l.size() + " source=" + m.get("source") : "";
            System.out.println("TIMING " + label + " run" + i + " " + ms + " ms" + size);
        }
    }

    @Test
    void timeSectionCalls() {
        String from = java.time.LocalDate.now().minusDays(Math.round((30 + 1 + 10) * 1.5) + 7).toString();
        String to = DateUtil.today();
        time("yesterday STOCH", () -> svc.getVolumeBreakoutYesterday(1L, 1L, "STOCH", 1));
        time("yesterday VOLUME", () -> svc.getVolumeBreakoutYesterday(1L, 1L, "VOLUME", 1));
        time("today STOCH", () -> svc.getVolumeBreakoutToday(1L, 1L, "STOCH"));
        time("today VOLUME", () -> svc.getVolumeBreakoutToday(1L, 1L, "VOLUME"));
        time("current STOCH", () -> svc.getVolumeBreakoutCurrent(1L, 1L, 5, true, null));
        time("current VOLUME", () -> svc.getVolumeBreakoutCurrent(1L, 1L, 5, true, Boolean.FALSE));
        time("trend STOCH 30 bars", () -> svc.getReconstructedTrend(1L, 1L, from, to, null, null, null,
            false, true, false, false, true, true, 5, true, true, true, true, true, 0.0, 1, true));
        time("trend VOLUME 30 bars", () -> svc.getReconstructedTrend(1L, 1L, from, to, null, null, null,
            false, true, false, false, true, true, 5, true, true, false, true, true, 0.0, 1, true));
    }

    /** Each bar averages the five its section finalized: same symbols as Yesterday Qualified. */
    @Test
    @SuppressWarnings("unchecked")
    void barBasketMatchesYesterdayQualified() {
        for (String strategy : java.util.List.of("STOCH", "VOLUME")) {
            Map<String, Object> y = svc.getVolumeBreakoutYesterday(1L, 1L, strategy, 1);
            String day = String.valueOf(y.get("trade_date"));
            java.util.Set<String> panel = new java.util.TreeSet<>();
            for (Map<String, Object> r : (java.util.List<Map<String, Object>>) y.get("top10"))
                panel.add(String.valueOf(r.get("symbol")).toUpperCase());
            Map<String, Object> t = svc.getReconstructedTrend(1L, 1L, day, day, null, null, null,
                false, true, false, false, true, true, 5, true, true, "STOCH".equals(strategy),
                true, true, 0.0, 1, true);
            java.util.Set<String> bar = new java.util.TreeSet<>();
            for (Map<String, Object> d : (java.util.List<Map<String, Object>>) t.get("days")) {
                if (!day.equals(String.valueOf(d.get("date")))) continue;
                Object syms = d.get("symbols");
                if (syms instanceof java.util.List<?> l) for (Object o : l) bar.add(String.valueOf(o).toUpperCase());
            }
            System.out.println("BASKET " + strategy + " " + day + " panel=" + panel + " bar=" + bar
                + " source=" + y.get("source") + " rs=" + y.get("rs_status"));
            org.junit.jupiter.api.Assertions.assertEquals(panel, bar, strategy + " " + day);
        }
    }
}
