package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.service.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Broker fetch and manual upload activity.
 *
 * <p>Task 2 (R5): Daily Bhavcopy from Broker runs as the Dhan backfill job. It used to be stored as
 * source BROKER, which nothing ever finished, so every later fetch and upload got DATA-ACTIVE.
 * <p>Task 3 (R6): files up to 2 MB upload; a larger one is refused with its name and the limit.
 */
class DataControllerActivityTest {

    private DhanHistoricalBackfillService backfill;
    private DataImportService importService;
    private NseExchangeFetchService nse;
    private DataFetchEngine engine;
    private final MarketCalendarService calendar = mock(MarketCalendarService.class);
    private DataController controller;
    private User user;
    private final Map<String, Object> job = new LinkedHashMap<>();

    @BeforeEach
    void setUp() throws Exception {
        backfill = mock(DhanHistoricalBackfillService.class);
        importService = mock(DataImportService.class);
        nse = mock(NseExchangeFetchService.class);
        engine = mock(DataFetchEngine.class);
        controller = new DataController(importService, mock(DhanBrokerService.class), backfill,
            nse, mock(IndexMembershipService.class), mock(IndexHistoryFetchService.class),
            engine, mock(DataWarehouseOperationService.class), mock(ManualDataService.class),
            mock(DataQualityService.class), mock(BackupCatalogueService.class), mock(StorageMonitorService.class),
            mock(InstitutionalActivityService.class), mock(PlatformTransactionManager.class), calendar);
        user = new User();
        user.setId(7L);
        job.put("status", "running");
        when(backfill.latestJob(any())).thenAnswer(i -> new LinkedHashMap<>(job));
        when(backfill.startHistoricalBackfill(any(), anyMap())).thenReturn(Map.of("message", "Dhan historical candle backfill started."));
        when(importService.decode(any(), any())).thenReturn("x");
        when(importService.importWarehouseText(any(), any(), any(), any())).thenReturn(Map.of("rowsImported", 1, "targetTable", "t"));
    }

    private ResponseEntity<ApiResponse<Map<String, Object>>> brokerBhavcopy() {
        return controller.fetchData(new LinkedHashMap<>(Map.of(
            "dataType", "Daily Bhavcopy (OHLCV)", "source", "Broker", "fromDate", "2026-12-18", "toDate", "2026-12-18")), user);
    }

    private ResponseEntity<ApiResponse<Map<String, Object>>> upload() {
        return controller.manualUpload("Daily Bhavcopy (OHLCV)", "Manual",
            new MockMultipartFile[]{ new MockMultipartFile("files", "a.csv", "text/csv", new byte[]{1}) }, user);
    }

    @Test
    void brokerCandleFetchIsStoredAsTheDhanJob() {
        Map<String, Object> a = brokerBhavcopy().getBody().getData();
        assertEquals("DHAN", a.get("source"));
        assertEquals("Dhan Historical Candles", a.get("dataType"));
        assertEquals("running", a.get("status"));
        assertEquals(Boolean.TRUE, a.get("async"));
    }

    @Test
    void whileTheJobRunsAnotherFetchAndAnUploadAreRefused() {
        brokerBhavcopy();
        assertEquals(409, brokerBhavcopy().getStatusCode().value());
        assertEquals(409, upload().getStatusCode().value());
    }

    @Test
    void afterTheJobEndsANewFetchAndAnUploadStartWithoutStop() {
        brokerBhavcopy();
        job.put("status", "completed");
        // T7: the second fetch starts without pressing Stop.
        ResponseEntity<ApiResponse<Map<String, Object>>> second = brokerBhavcopy();
        assertEquals(200, second.getStatusCode().value());
        assertEquals("running", second.getBody().getData().get("status"));
        job.put("status", "failed");
        assertEquals(200, upload().getStatusCode().value());
        verify(backfill, times(2)).startHistoricalBackfill(any(), anyMap());
    }

    private ResponseEntity<ApiResponse<Map<String, Object>>> uploadOfSize(String name, int bytes) {
        return controller.manualUpload("Daily Bhavcopy (OHLCV)", "Manual",
            new MockMultipartFile[]{ new MockMultipartFile("files", name, "text/csv", new byte[bytes]) }, user);
    }

    @Test
    void aFileOf1point9MbUploads() {
        job.put("status", "idle");
        ResponseEntity<ApiResponse<Map<String, Object>>> r = uploadOfSize("bhav-1.9.csv", (int) (1.9 * 1024 * 1024));
        assertEquals(200, r.getStatusCode().value());
        assertEquals(1, r.getBody().getData().get("rowsImported"));
    }

    @Test
    void aFileOf2point1MbIsRefusedWithItsNameAndTheLimit() {
        job.put("status", "idle");
        ResponseEntity<ApiResponse<Map<String, Object>>> r = uploadOfSize("bhav-2.1.csv", (int) (2.1 * 1024 * 1024));
        assertEquals(400, r.getStatusCode().value());
        String msg = String.valueOf(r.getBody().getMessage());
        assertTrue(msg.contains("bhav-2.1.csv is 2.1 MB"), msg);
        assertTrue(msg.contains("2 MB or smaller"), msg);
    }

    @Test
    void theServerDefaultLimitIs2Mb() throws Exception {
        // Spring refuses a file above spring.servlet.multipart.max-file-size before the controller
        // sees it; at 1 MB a 1.5 MB file never reached the 2 MB check above.
        try (var in = getClass().getResourceAsStream("/application.yml")) {
            String yml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(yml.contains("max-file-size: ${MAX_FILE_SIZE_MB:2}MB"), "default must be 2 MB");
        }
    }

    // ── Task 4: Option Chain and FII/DII from NSE ───────────────────────────────

    private ResponseEntity<ApiResponse<Map<String, Object>>> nseFetch(String dataType) {
        job.put("status", "idle");
        // No dates: Option Chain is a current snapshot.
        return controller.fetchData(new LinkedHashMap<>(Map.of("dataType", dataType, "source", "NSE")), user);
    }

    @Test
    void nseOptionChainGoesToTheOptionChainHandlerNotTheBhavcopyList() throws Exception {
        when(nse.fetch(eq("Option Chain"), eq("NSE"), any(), any()))
            .thenReturn(Map.of("rowsImported", 412, "targetTable", "option_chain", "message", "Fetched current NIFTY option-chain snapshot"));
        Map<String, Object> a = nseFetch("Option Chain").getBody().getData();
        assertEquals("completed", a.get("status"));
        assertEquals(412, a.get("rowsSaved"));
        assertEquals("option_chain", a.get("targetTable"));
        verify(engine, never()).smartFetch(any(), any(), any(), any());   // T6: no equity file requested
    }

    @Test
    void nseOptionChainWithZeroRowsIsNoData() throws Exception {
        when(nse.fetch(any(), any(), any(), any())).thenReturn(Map.of("rowsImported", 0, "message", "imported 0 option rows"));
        assertEquals("no_data", nseFetch("Option Chain").getBody().getData().get("status"));
    }

    @Test
    void nseRefusingWith403IsShownAsTheErrorNotWorkedAround() throws Exception {
        when(nse.fetch(any(), any(), any(), any()))
            .thenThrow(new IllegalStateException("NSE option chain could not be fetched: HTTP 403", new IllegalStateException("HTTP 403")));
        Map<String, Object> a = nseFetch("Option Chain").getBody().getData();
        assertEquals("failed", a.get("status"));
        assertTrue(String.valueOf(a.get("reason")).contains("NSE refused the request (HTTP 403)"), String.valueOf(a.get("reason")));
        verify(nse, times(1)).fetch(any(), any(), any(), any());   // tried once, no retry through another route
    }

    @Test
    void nseFiiDiiGoesToTheFiiDiiHandler() throws Exception {
        when(nse.fetch(eq("FII/DII Data"), eq("NSE"), any(), any()))
            .thenReturn(Map.of("rowsImported", 1, "targetTable", "fii_dii_data", "message", "imported 1 date row(s)"));
        Map<String, Object> a = nseFetch("FII/DII Data").getBody().getData();
        assertEquals("completed", a.get("status"));
        assertEquals("fii_dii_data", a.get("targetTable"));
        verify(engine, never()).smartFetch(any(), any(), any(), any());
    }

    @Test
    void otherNseTypesStillNeedDates() {
        job.put("status", "idle");
        ResponseEntity<ApiResponse<Map<String, Object>>> r = controller.fetchData(
            new LinkedHashMap<>(Map.of("dataType", "Daily Bhavcopy (OHLCV)", "source", "NSE")), user);
        assertEquals(400, r.getStatusCode().value());
    }

    // ── Task 5: default dates ───────────────────────────────────────────────────

    @Test
    void overviewGivesTheLastCompletedTradingDayForTheDefaultDates() {
        when(calendar.lastCompletedTradingDay()).thenReturn(java.time.LocalDate.of(2026, 12, 21));
        Map<String, Object> data = controller.overview(user).getBody().getData();
        assertEquals("2026-12-21", data.get("lastCompletedTradingDay"));
    }
}
