package com.traderakshak.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Part C guard: Eligible Stock 0-5% must list the same stocks, in the same order, with the same value
 * in every existing column, before and after the Stock Outlook column was added.
 *
 * <p>The golden files were captured from the untouched code on 2026-12-22, by running this test once
 * with {@code -Deligible.golden.capture=true} against the local database. They hold the three most
 * recent past sessions on which at least one stock qualified, whose previous session is stored and whose
 * list repeats exactly when asked twice (all stocks listed, failed ones too).
 *
 * <p>Fields whose names start with {@code outlook} or {@code stock_outlook} are the new column and are
 * left out of the comparison; nothing else is. If the stored prices of those days are ever changed
 * (a re-fetch), the files must be captured again from code that has not changed the conditions.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {"spring.datasource.password=123456", "sync.enabled=false",
                                  "server.ssl.enabled=false"})
class EligibleListRegressionIT {

    static final Path DIR = Path.of("src/test/resources/golden/eligible");
    static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT)
        .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    @Autowired EligibleStockQualificationService svc;
    @PersistenceContext EntityManager em;

    @Test
    void sameStocksSameOrderSameValues() throws Exception {
        if (Boolean.getBoolean("eligible.golden.capture")) { capture(); return; }
        List<Path> files;
        try (var s = Files.list(DIR)) { files = s.filter(p -> p.toString().endsWith(".json")).sorted().toList(); }
        assertTrue(files.size() >= 3, "three golden sessions are needed, found " + files.size());
        for (Path f : files) {
            String date = f.getFileName().toString().replace(".json", "");
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> want = JSON.readValue(f.toFile(), List.class);
            List<Map<String, Object>> got = normalised(svc.qualify(1L, 1L, date));
            assertEquals(want.size(), got.size(), date + ": number of listed stocks");
            for (int i = 0; i < want.size(); i++) {
                assertEquals(want.get(i), got.get(i), date + ": row " + (i + 1) + " (" + want.get(i).get("symbol") + ")");
            }
            System.out.println("ELIGIBLE regression " + date + ": " + got.size() + " rows identical");
        }
    }

    /** The listed rows (qualified first, then failed) as plain JSON values, without the new column. */
    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> normalised(Map<String, Object> result) throws Exception {
        List<Map<String, Object>> rows = new ArrayList<>((List<Map<String, Object>>) result.getOrDefault("stocks", List.of()));
        Object failed = result.get("failed_stocks");
        if (failed instanceof List<?> l) rows.addAll((List<Map<String, Object>>) l);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new TreeMap<>();
            r.forEach((k, v) -> { if (!k.startsWith("outlook") && !k.startsWith("stock_outlook")) m.put(k, v); });
            out.add(m);
        }
        // Round-trip through JSON so the stored file and a fresh result compare value by value.
        return JSON.readValue(JSON.writeValueAsBytes(out), List.class);
    }

    @SuppressWarnings("unchecked")
    private void capture() throws Exception {
        Files.createDirectories(DIR);
        List<Object> days = em.createNativeQuery("SELECT trade_date::text FROM broker_market_candles "
            + "WHERE upper(coalesce(candle_mode,''))='DAILY' AND close>0 GROUP BY trade_date "
            + "HAVING count(*) >= 1000 ORDER BY trade_date DESC LIMIT 60").getResultList();
        int saved = 0;
        for (Object d : days) {
            Map<String, Object> r = svc.qualify(1L, 1L, String.valueOf(d));
            if (Boolean.TRUE.equals(r.get("live_session"))) continue;
            List<Map<String, Object>> rows = normalised(r);
            if (!(r.get("qualified") instanceof Number q) || q.intValue() == 0) continue;
            // A day whose previous session is not stored is judged on whatever the caches hold, so its
            // list is not repeatable; only complete days are fit to be a regression baseline.
            if (r.get("missing_day") != null) continue;
            if (!rows.equals(normalised(svc.qualify(1L, 1L, String.valueOf(d))))) continue;
            JSON.writeValue(DIR.resolve(d + ".json").toFile(), rows);
            System.out.println("CAPTURED " + d + ": " + rows.size() + " rows");
            if (++saved == 3) break;
        }
        assertEquals(3, saved, "three past sessions with at least one qualified stock");
    }
}
