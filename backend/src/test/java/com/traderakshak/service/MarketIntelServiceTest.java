package com.traderakshak.service;

import com.traderakshak.entity.User;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Market Intelligence: institute scope reads only stored rows on or before the cut-off; platform reads live. */
class MarketIntelServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 15);
    private static final LocalDate CUT = TODAY.minusDays(30);

    private final MarketRegimeService regime = mock(MarketRegimeService.class);
    private final SectorOpportunityService scan = mock(SectorOpportunityService.class);
    private final DataLagService lag = mock(DataLagService.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final MarketIntelService svc = new MarketIntelService(regime, scan, lag, jdbc);
    private final User user = mock(User.class);

    private void scope(DataLagService.Scope s) {
        boolean inst = s == DataLagService.Scope.INSTITUTE;
        when(lag.cutoffFor(user)).thenReturn(new DataLagService.Cutoff(s, inst ? 30 : 0, TODAY, inst ? CUT : TODAY,
            inst ? CUT : TODAY, inst ? DataLagService.Mode.DELAYED : DataLagService.Mode.LIVE));
    }

    private static Map<String, Object> stored(String date, String status, double score) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("trade_date", date); m.put("market_status", status); m.put("market_health_score", score);
        m.put("pct_above_20dma", 40.0); m.put("pct_above_50dma", 45.0); m.put("pct_above_100dma", 50.0); m.put("pct_above_200dma", 55.0);
        m.put("advancing", 200); m.put("declining", 250); m.put("advance_decline_ratio", 0.8);
        m.put("new_highs", 10); m.put("new_lows", 12); m.put("volume_participation_pct", 30.0);
        m.put("composite_rsi", 48.0); m.put("composite_rsi_state", "NEUTRAL"); m.put("composite_trend", "NEUTRAL");
        m.put("total_stocks", 498); m.put("universe", "Nifty 500"); m.put("computed_at", date + " 16:00:00");
        return m;
    }

    @Test
    void oneComputationIsSharedByLoginsOnTheSameCutOffButNotAcrossCutOffs() throws Exception {
        scope(DataLagService.Scope.INSTITUTE);
        when(regime.history(anyInt(), anyString())).thenReturn(List.of(stored("2026-11-14", "NO TRADE MARKET", 44.0)));

        // 20 Home pages at once: one computation, the same answer for all.
        var pool = java.util.concurrent.Executors.newFixedThreadPool(20);
        List<java.util.concurrent.Future<Map<String, Object>>> all = new ArrayList<>();
        for (int i = 0; i < 20; i++) all.add(pool.submit(() -> svc.intel(user)));
        Map<String, Object> first = all.get(0).get();
        for (var f : all) assertSame(first, f.get());
        pool.shutdown();
        verify(regime, times(1)).history(anyInt(), anyString());

        // A login on another cut-off gets its own computation.
        User other = mock(User.class);
        when(lag.cutoffFor(other)).thenReturn(new DataLagService.Cutoff(DataLagService.Scope.INSTITUTE, 30, TODAY,
            CUT.minusDays(1), CUT.minusDays(1), DataLagService.Mode.DELAYED));
        svc.intel(other);
        verify(regime, times(2)).history(anyInt(), anyString());
    }

    @Test
    void instituteReadsTheStoredRowOnOrBeforeTheCutOffAndNeverTheLiveEngine() {
        scope(DataLagService.Scope.INSTITUTE);
        when(regime.history(anyInt(), eq(CUT.toString()))).thenReturn(List.of(
            stored("2026-11-14", "NO TRADE MARKET", 44.0), stored("2026-11-13", "SELL MARKET", 38.0)));

        Map<String, Object> out = svc.intel(user);

        verify(regime).history(MarketIntelService.HISTORY_SESSIONS, CUT.toString());
        verify(regime, never()).history(anyInt());
        verify(regime, never()).marketHealth();
        verify(regime, never()).marketHealth(anyBoolean());
        verify(regime, never()).nifty500Coverage();
        verifyNoInteractions(scan);
        assertEquals("STORED", out.get("source"));
        assertEquals("2026-11-14", out.get("as_of"));
        assertTrue(((String) out.get("as_of")).compareTo(CUT.toString()) <= 0);
        @SuppressWarnings("unchecked") Map<String, Object> o = (Map<String, Object>) out.get("overview");
        assertEquals("NO_TRADE", o.get("condition"));
        assertEquals(6.0, o.get("score_change"));
        assertNull(o.get("size_guide"), "no size guide on institute screens");
        // Sector snapshots and index closes are asked for on or before the cut-off, never later.
        verify(jdbc).queryForList(eq(MarketIntelService.SECTOR_ROWS_SQL), eq(java.sql.Date.valueOf(CUT)), anyInt());
        verify(jdbc).queryForList(eq(MarketIntelService.INDEX_SQL), eq("Nifty 500"), eq("2026-11-13"), eq("2026-11-14"));
    }

    @Test
    void instituteWithNoStoredRowGetsNoDataNotZeros() {
        scope(DataLagService.Scope.INSTITUTE);
        when(regime.history(anyInt(), anyString())).thenReturn(List.of());
        Map<String, Object> out = svc.intel(user);
        assertEquals(false, out.get("available"));
        assertNull(out.get("overview"));
        assertTrue(String.valueOf(out.get("message")).contains(CUT.toString()));
        verify(regime, never()).marketHealth();
    }

    @Test
    void platformReadsTheLiveEngineAndAllHistory() {
        scope(DataLagService.Scope.PLATFORM);
        Map<String, Object> live = new LinkedHashMap<>(stored("2026-12-15", "BUY MARKET", 64.0));
        live.put("success", true); live.put("as_of", "2026-12-15");
        when(regime.marketHealth()).thenReturn(live);
        when(regime.history(anyInt(), isNull())).thenReturn(List.of(stored("2026-12-12", "NO TRADE MARKET", 50.0)));
        when(scan.scan()).thenReturn(Map.of("success", false));
        when(regime.nifty500Coverage()).thenReturn(Map.of("members", 500));

        Map<String, Object> out = svc.intel(user);

        verify(regime).history(MarketIntelService.HISTORY_SESSIONS, null);
        assertEquals("LIVE", out.get("source"));
        @SuppressWarnings("unchecked") Map<String, Object> o = (Map<String, Object>) out.get("overview");
        assertEquals("BUY", o.get("condition"));
        assertEquals(14.0, o.get("score_change"));
        assertNotNull(o.get("size_guide"));
    }

    @Test
    void theRebuiltBreakdownUsesTheEngineFormula() {
        Map<String, Object> r = MarketIntelService.fromStored(stored("2026-11-14", "NO TRADE MARKET", 0));
        @SuppressWarnings("unchecked") Map<String, Map<String, Object>> bd = (Map<String, Map<String, Object>>) r.get("score_breakdown");
        assertEquals(6.0, bd.get("above_20dma").get("earned"));        // 15 x 40%
        assertEquals(11.3, bd.get("above_50dma").get("earned"));       // 25 x 45% = 11.25
        assertEquals(13.8, bd.get("above_200dma").get("earned"));      // 25 x 55% = 13.75
        assertEquals(6.0, bd.get("advance_decline").get("earned"));    // 15 x 0.8/2
        assertEquals(3.0, bd.get("volume_participation").get("earned"));
        assertEquals(2.5, bd.get("composite_trend").get("earned"));
        assertEquals(2.5, bd.get("composite_rsi").get("earned"));
        assertNull(r.get("unchanged"), "unchanged is not stored and is never guessed");
    }

    @Test
    void zeroHighsAndLowsIsNoDataNotARedZero() {
        Map<String, Object> row = stored("2026-11-14", "SELL MARKET", 30);
        row.put("new_highs", 0); row.put("new_lows", 0);
        @SuppressWarnings("unchecked") Map<String, Object> b = (Map<String, Object>)
            MarketIntelService.overview(MarketIntelService.fromStored(row), null, false).get("breadth");
        assertEquals("NO_DATA", b.get("highs_lows_status"));
    }

    @Test
    void alertsReportConditionChangesAndDivergences() {
        Map<String, Object> a = stored("2026-11-12", "SELL MARKET", 35.0);
        Map<String, Object> b = stored("2026-11-13", "NO TRADE MARKET", 45.0);
        b.put("advance_decline_ratio", 1.4); b.put("new_highs", 3); b.put("new_lows", 20);
        List<Map<String, Object>> alerts = MarketIntelService.alerts(List.of(a, b));
        assertTrue(alerts.stream().anyMatch(x -> "CONDITION_CHANGE".equals(x.get("kind")) && "UP".equals(x.get("direction"))));
        assertTrue(alerts.stream().anyMatch(x -> "AD_VS_HIGHS_LOWS".equals(x.get("code"))));
    }

    @Test
    void conditionsFollowTheEngineBands() {
        assertEquals(MarketIntelService.Condition.STRONG_BUY, MarketIntelService.Condition.of("STRONG BUY MARKET"));
        assertEquals(MarketIntelService.Condition.NO_TRADE, MarketIntelService.Condition.of("NO TRADE MARKET"));
        assertEquals(MarketIntelService.Condition.STRONG_SELL, MarketIntelService.Condition.of("STRONG SELL MARKET"));
        assertNull(MarketIntelService.Condition.of("whatever"));
    }

    @Test
    void sectorsSayHistoryBuildingUntilThirtySessions() {
        scope(DataLagService.Scope.INSTITUTE);
        when(regime.history(anyInt(), anyString())).thenReturn(List.of());
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("trade_date", "2026-11-14"); s.put("back", 0L); s.put("sector", "Banks"); s.put("sector_health_score", 55.0);
        when(jdbc.queryForList(eq(MarketIntelService.SECTOR_ROWS_SQL), any(java.sql.Date.class), anyInt())).thenReturn(List.of(s));
        @SuppressWarnings("unchecked") Map<String, Object> sec = (Map<String, Object>) svc.intel(user).get("sectors");
        assertEquals(true, sec.get("history_building"));
        assertEquals(1, sec.get("history_days"));
        assertEquals("SNAPSHOT", sec.get("source"));
        @SuppressWarnings("unchecked") Map<String, Object> rot = (Map<String, Object>) ((List<Map<String, Object>>) sec.get("rows")).get(0).get("rotation");
        assertNull(rot.get("m1"));
    }

    @Test
    void exportIsBoundedByTheCutOffForInstitutes() {
        scope(DataLagService.Scope.INSTITUTE);
        when(regime.historyCsv(anyInt(), any())).thenReturn(new byte[0]);
        svc.exportCsv(user);
        verify(regime).historyCsv(2000, CUT.toString());
        scope(DataLagService.Scope.PLATFORM);
        svc.exportCsv(user);
        verify(regime).historyCsv(2000, null);
    }

    @Test
    void theSqlIsParameterised() {
        assertFalse(MarketIntelService.SECTOR_ROWS_SQL.contains("'"));
        assertFalse(MarketIntelService.INDEX_SQL.contains("'"));
        assertTrue(SectorSnapshotService.UPSERT_SQL.contains("VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?, now())"));
    }
}
