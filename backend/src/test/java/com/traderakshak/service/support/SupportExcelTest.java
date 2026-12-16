package com.traderakshak.service.support;

import com.traderakshak.entity.User;
import com.traderakshak.repository.UserRepository;
import com.traderakshak.service.support.SupportDeskService.Kind;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Phase 6 Excel upload: the supplied templates' columns, one error list per row, nothing imported while any row fails. */
class SupportExcelTest {

    private static byte[] book(List<String> headers, String[]... rows) throws Exception {
        try (XSSFWorkbook b = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet s = b.createSheet("System Issue");
            Row h = s.createRow(0);
            for (int c = 0; c < headers.size(); c++) h.createCell(c).setCellValue(headers.get(c));
            for (int i = 0; i < rows.length; i++) {
                Row r = s.createRow(i + 1);
                for (int c = 0; c < rows[i].length; c++) r.createCell(c).setCellValue(rows[i][c]);
            }
            b.write(out);
            return out.toByteArray();
        }
    }

    private final SupportDeskService desk = mock(SupportDeskService.class);
    private final UserRepository users = mock(UserRepository.class);
    private final SupportExcelService excel = new SupportExcelService(desk, users);
    private final User staff = new User();

    SupportExcelTest() {
        staff.setId(9L);
        when(desk.has(any(), anyString())).thenReturn(true);
        User raiser = new User();
        raiser.setId(12L);
        when(users.findByTrUserId("TR-2026-000012")).thenReturn(Optional.of(raiser));
        when(desk.createIssue(any(), any(), anyMap())).thenReturn(Map.of("ref_no", "SI-2612-0009"));
    }

    @Test
    void theSuppliedTemplatesShipUnchanged() throws Exception {
        assertTrue(excel.template(Kind.ISSUE).length > 1000);
        assertEquals(SupportExcelService.ISSUE_HEADERS, SupportExcelService.read(excel.template(Kind.ISSUE), SupportExcelService.ISSUE_HEADERS).isEmpty()
            ? SupportExcelService.ISSUE_HEADERS : List.of("rows in an empty template"));
        assertTrue(SupportExcelService.read(excel.template(Kind.FEEDBACK), SupportExcelService.FEEDBACK_HEADERS).isEmpty());
    }

    @Test
    void aMovedColumnIsRefused() throws Exception {
        List<String> moved = new java.util.ArrayList<>(SupportExcelService.ISSUE_HEADERS);
        java.util.Collections.swap(moved, 1, 2);
        SupportException e = assertThrows(SupportException.class, () -> excel.upload(staff, Kind.ISSUE, book(moved, new String[]{"x"}), false));
        assertTrue(e.getMessage().contains("Column B"));
    }

    @Test
    void everyBadRowGetsItsOwnErrorsAndNothingIsImported() throws Exception {
        byte[] f = book(SupportExcelService.ISSUE_HEADERS,
            new String[]{"TR-2026-000012", "Orders", "Order window freezes", "Stops on Submit.", "I cannot trade or work", "15-12-2026 10:05", "", "", "Chrome"},
            new String[]{"NOPE-1", "Spaceship", "", "x", "Very bad", "2026/12/15", "", "", ""},
            new String[]{"TR-2026-000012", "Login", "OTP issue", "My otp: 123456 and account 123456789012", "Cosmetic or minor", "15-12-2026 09:00", "", "", ""});
        Map<String, Object> r = excel.upload(staff, Kind.ISSUE, f, true);
        assertEquals(3, r.get("total"));
        assertEquals(2L, r.get("errors"));
        assertEquals(false, r.get("committed"));
        @SuppressWarnings("unchecked") List<Map<String, Object>> rows = (List<Map<String, Object>>) r.get("rows");
        assertEquals(true, rows.get(0).get("ok"));
        @SuppressWarnings("unchecked") List<String> e2 = (List<String>) rows.get(1).get("errors");
        assertEquals(3, rows.get(1).get("row"));
        assertTrue(e2.stream().anyMatch(s -> s.contains("No login has User ID NOPE-1")));
        assertTrue(e2.stream().anyMatch(s -> s.contains("Module \"Spaceship\"")));
        assertTrue(e2.stream().anyMatch(s -> s.contains("Title is empty")));
        assertTrue(e2.stream().anyMatch(s -> s.contains("Impact \"Very bad\"")));
        assertTrue(e2.stream().anyMatch(s -> s.contains("DD-MM-YYYY HH:MM")));
        @SuppressWarnings("unchecked") List<String> e3 = (List<String>) rows.get(2).get("errors");
        assertTrue(e3.stream().anyMatch(s -> s.contains("password, OTP, PIN")));
        verify(desk, never()).createIssue(any(), any(), anyMap());
    }

    @Test
    void aCleanFileImportsForTheUserNamedOnEachRow() throws Exception {
        byte[] f = book(SupportExcelService.ISSUE_HEADERS,
            new String[]{"TR-2026-000012", "Orders", "Order window freezes", "Stops on Submit.", "I cannot trade or work", "15-12-2026 10:05", "Open > Submit", "Request timed out", "Chrome"});
        assertEquals(false, excel.upload(staff, Kind.ISSUE, f, false).get("committed"));
        verify(desk, never()).createIssue(any(), any(), anyMap());
        Map<String, Object> r = excel.upload(staff, Kind.ISSUE, f, true);
        assertEquals(List.of("SI-2612-0009"), r.get("refs"));
        verify(desk).createIssue(same(staff), argThat(u -> u.getId() == 12L), argThat(b -> "BLOCKED".equals(b.get("impact"))
            && String.valueOf(b.get("description")).contains("Request timed out") && "2026-12-15 10:05".equals(b.get("observedAt"))));
    }

    @Test
    void aDeskWithoutTheRightQueueIsRefused() throws Exception {
        when(desk.has(any(), anyString())).thenReturn(false);
        SupportException e = assertThrows(SupportException.class, () -> excel.upload(staff, Kind.FEEDBACK, book(SupportExcelService.FEEDBACK_HEADERS), false));
        assertEquals(403, e.getStatus());
    }
}
