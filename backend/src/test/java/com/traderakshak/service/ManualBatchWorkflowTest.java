package com.traderakshak.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Task 6 (R8): manual bulk upload.
 * <ul>
 *   <li>A missing session is uploaded as NEW_RECORD, a stored one as CORRECTION (every row was CORRECTION).</li>
 *   <li>A failed "is it stored?" lookup stops the upload (it answered "no").</li>
 *   <li>Batch submit, review and apply; the uploader and the submitter cannot approve (MU-6).</li>
 * </ul>
 */
class ManualBatchWorkflowTest {

    private EntityManager em;
    private Query q;
    private ManualDataService service;
    private final List<Map<String, Object>> createdRows = new ArrayList<>();

    private static final String HEADER = "exchange,symbol,instrument_id,trade_date,timeframe,open,high,low,close,"
        + "previous_close,volume,turnover,vwap,delivery_quantity,delivery_percentage,source,remarks";

    @BeforeEach
    void setUp() {
        em = mock(EntityManager.class);
        q = mock(Query.class);
        when(em.createNativeQuery(anyString())).thenReturn(q);
        when(q.setParameter(anyInt(), any())).thenReturn(q);
        when(q.getSingleResult()).thenReturn(0L);     // code lookups find no clash; the batch gets id 0
        when(q.executeUpdate()).thenReturn(1);
        service = spy(new ManualDataService(em));
        doAnswer(i -> {
            Map<String, Object> row = new LinkedHashMap<>(i.getArgument(2));
            createdRows.add(row);
            Map<String, Object> created = new LinkedHashMap<>();
            created.put("id", (long) createdRows.size());
            created.put("entry_code", "MAN-" + createdRows.size());
            created.put("validation_valid", true);
            return created;
        }).when(service).createEntry(any(), any(), anyMap());
    }

    private static String csvRow(String symbol, String date) {
        return "NSE," + symbol + ",," + date + ",1d,100,110,95,105,100,1000,,,,,NSE,";
    }

    @Test
    void aMissingSessionIsANewRecordAndAStoredOneACorrection() {
        doAnswer(i -> "INFY".equals(((Map<?, ?>) i.getArgument(0)).get("symbol"))).when(service).recordExists(anyMap());
        Map<String, Object> out = service.uploadBatch(1L, null, "TECHNICAL", "DAILY_OHLCV", "NSE", "f.csv",
            HEADER + "\n" + csvRow("INFY", "2026-12-18") + "\n" + csvRow("TCS", "2026-12-18"));
        assertEquals("CORRECTION", createdRows.get(0).get("entryKind"));   // INFY is stored
        assertEquals("NEW_RECORD", createdRows.get(1).get("entryKind"));   // TCS is missing
        assertEquals(1, out.get("existing_rows"));
        assertEquals(1, out.get("new_rows"));
    }

    @Test
    void aFailedLookupStopsTheUploadInsteadOfCountingTheRowAsNew() {
        when(q.getSingleResult()).thenReturn(0L).thenReturn(0L).thenThrow(new RuntimeException("connection reset"));
        IllegalStateException ex = assertThrows(IllegalStateException.class, () ->
            service.uploadBatch(1L, null, "TECHNICAL", "DAILY_OHLCV", "NSE", "f.csv", HEADER + "\n" + csvRow("INFY", "2026-12-18")));
        assertTrue(ex.getMessage().contains("upload was stopped"), ex.getMessage());
        assertTrue(createdRows.isEmpty(), "no row may be drafted once the lookup has failed");
    }

    @Test
    void entryKindRules() {
        assertEquals("NEW_RECORD", ManualDataService.entryKindFor(true, false));
        assertEquals("CORRECTION", ManualDataService.entryKindFor(true, true));
        assertEquals("CORRECTION", ManualDataService.entryKindFor(true, null));    // not looked up: an invalid row
        assertEquals("CORRECTION", ManualDataService.entryKindFor(false, null));   // fundamentals: unchanged
        assertTrue(ManualDataService.canLookUp(Map.of("symbol", "INFY", "trade_date", "2026-12-18")));
        assertFalse(ManualDataService.canLookUp(Map.of("symbol", "INFY", "trade_date", "18-12-2026")));
        assertFalse(ManualDataService.canLookUp(Map.of("symbol", "", "trade_date", "2026-12-18")));
    }

    private void batch(long createdBy, Long submittedBy) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("id", 9L);
        b.put("batch_code", "BAT-1");
        b.put("created_by", createdBy);
        b.put("submitted_by", submittedBy);
        b.put("status", "SUBMITTED");
        doReturn(b).when(service).batchSummary(9L);
    }

    @Test
    void theUploaderCannotApproveTheBatch() {
        batch(5L, 6L);
        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> service.reviewBatch(5L, 9L, true, null));
        assertTrue(ex.getMessage().contains("proposed this batch"), ex.getMessage());
    }

    @Test
    void theSubmitterCannotApproveTheBatch() {
        batch(5L, 6L);
        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> service.reviewBatch(6L, 9L, true, null));
        assertTrue(ex.getMessage().contains("submitted this batch"), ex.getMessage());
    }

    @Test
    void aSecondUserApprovesEverySubmittedRow() {
        batch(5L, 6L);
        when(q.getResultList()).thenReturn(List.of(11L, 12L));
        doReturn(Map.of()).when(service).review(anyLong(), anyLong(), anyBoolean(), any());
        Map<String, Object> out = service.reviewBatch(7L, 9L, true, "ok");
        verify(service).review(7L, 11L, true, "ok");
        verify(service).review(7L, 12L, true, "ok");
        assertEquals(2, out.get("approved_rows"));
    }

    @Test
    void theUploaderMayStillRejectTheirOwnBatch() {
        batch(5L, 6L);
        when(q.getResultList()).thenReturn(List.of(11L));
        doReturn(Map.of()).when(service).review(anyLong(), anyLong(), anyBoolean(), any());
        assertEquals(1, service.reviewBatch(5L, 9L, false, "wrong file").get("rejected_rows"));
    }

    @Test
    void submitBatchSubmitsOnlyValidDrafts() {
        batch(5L, null);
        // First query: valid drafts; second: invalid drafts left behind.
        when(q.getResultList()).thenReturn(List.of(11L, 12L)).thenReturn(List.of(13L));
        doReturn(Map.of()).when(service).submit(anyLong(), anyLong());
        Map<String, Object> out = service.submitBatch(5L, 9L);
        verify(service, times(2)).submit(eq(5L), anyLong());
        assertEquals(2, out.get("submitted_rows"));
        assertEquals(1, out.get("invalid_rows_left_as_drafts"));
    }

    @Test
    void applyBatchReportsARefusedRowAndAppliesTheRest() {
        batch(5L, 6L);
        when(q.getResultList()).thenReturn(List.of(11L, 12L));
        doReturn(Map.of()).when(service).apply(7L, 11L);
        doThrow(new IllegalStateException("A DAILY record already exists for TCS on 2026-12-18."))
            .when(service).apply(7L, 12L);
        doReturn(Map.of("row_number", 3, "symbol", "TCS")).when(service).byId(12L);
        Map<String, Object> out = service.applyBatch(7L, 9L);
        assertEquals(1, out.get("applied_rows"));
        List<?> refused = (List<?>) out.get("refused_rows");
        assertEquals(1, refused.size());
        assertEquals(3, ((Map<?, ?>) refused.get(0)).get("row_number"));
    }
}
