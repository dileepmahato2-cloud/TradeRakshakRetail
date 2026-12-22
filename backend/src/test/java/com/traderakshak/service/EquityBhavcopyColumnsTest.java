package com.traderakshak.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The current NSE equity bhavcopy names its columns TtlTradgVol, PrvsClsgPric and SctySrs.
 * The importer did not read them, so every fetched day was stored with zero volume.
 */
class EquityBhavcopyColumnsTest {

    private record Write(String sql, Map<Integer, Object> params) { }

    private final List<Write> writes = new ArrayList<>();
    private DataImportService service;

    @BeforeEach
    void setUp() {
        EntityManager em = mock(EntityManager.class);
        when(em.createNativeQuery(anyString())).thenAnswer(call -> {
            Write w = new Write(call.getArgument(0), new HashMap<>());
            writes.add(w);
            Query q = mock(Query.class);
            when(q.setParameter(anyInt(), any())).thenAnswer(p -> {
                w.params().put(p.getArgument(0), p.getArgument(1));
                return q;
            });
            when(q.executeUpdate()).thenReturn(1);
            return q;
        });
        service = new DataImportService();
        ReflectionTestUtils.setField(service, "em", em);
    }

    private List<Write> candles() {
        return writes.stream().filter(w -> w.sql().startsWith("INSERT INTO broker_market_candles")).toList();
    }

    @Test
    @DisplayName("volume, previous close and series are read from the current NSE file")
    void readsCurrentColumns() {
        int rows = service.parseEquityBhav("""
            TradDt,TckrSymb,SctySrs,OpnPric,HghPric,LwPric,ClsPric,PrvsClsgPric,TtlTradgVol
            2026-12-21,TESTCO,EQ,100,110,95,105,99,123456
            2026-12-21,TESTCO,N1,1000,1000,1000,1000,1000,5
            """, "2026-12-21", "NSE");

        assertEquals(1, rows, "the bond series must not overwrite the equity row");
        Map<Integer, Object> p = candles().get(0).params();
        assertEquals(105.0, p.get(9));
        assertEquals(99.0, p.get(10));
        assertEquals(123456.0, p.get(12));
        assertEquals(123456.0, p.get(13));
    }

    @Test
    @DisplayName("the older column names still work")
    void readsOlderColumns() {
        service.parseEquityBhav("""
            SYMBOL,SERIES,OPEN_PRICE,HIGH_PRICE,LOW_PRICE,CLOSE_PRICE,PREV_CLOSE,TTL_TRD_QNTY,DELIV_QTY,DELIV_PER
            TESTCO,EQ,100,110,95,105,99,1000,400,40
            """, "2026-12-21", "NSE");

        Map<Integer, Object> p = candles().get(0).params();
        assertEquals(99.0, p.get(10));
        assertEquals(1000.0, p.get(12));
        assertEquals(400.0, p.get(14));
        assertEquals(40.0, p.get(15));
    }

    @Test
    @DisplayName("a zero in the file never replaces a stored volume or delivery figure")
    void zeroDoesNotOverwrite() {
        service.parseEquityBhav("""
            TckrSymb,SctySrs,OpnPric,HghPric,LwPric,ClsPric,PrvsClsgPric,TtlTradgVol
            TESTCO,EQ,100,110,95,105,99,10
            """, "2026-12-21", "NSE");

        String sql = candles().get(0).sql();
        for (String col : List.of("volume", "total_volume", "delivery_volume", "delivery_pct")) {
            assertTrue(sql.contains(col + "=COALESCE(NULLIF(EXCLUDED." + col + ",0),broker_market_candles." + col + ")"), col);
        }
    }
}
