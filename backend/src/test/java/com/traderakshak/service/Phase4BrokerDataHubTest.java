package com.traderakshak.service;

import com.traderakshak.exception.TradeRakshakException;
import com.traderakshak.security.SecretCipher;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Phase 4: generic broker fields and secrets, and the Data Hub upload checks. */
class Phase4BrokerDataHubTest {

    private static final List<BrokerHubService.Field> ANGEL = List.of(
        new BrokerHubService.Field("api_key", "API key", "SECRET", true, "ONCE", null, null),
        new BrokerHubService.Field("client_code", "Client code", "TEXT", true, "ONCE", null, "^[A-Za-z0-9]{3,20}$"),
        new BrokerHubService.Field("pin", "PIN", "SECRET", true, "ONCE", null, "^[0-9]{4,6}$"));

    @Test
    void theFormIsCheckedAgainstTheBrokersFields() {
        assertEquals(Set.of("api_key", "client_code", "pin"),
            BrokerHubService.check(ANGEL, Map.of("api_key", "k", "client_code", "A123", "pin", "1234"), true).keySet());
        assertThrows(TradeRakshakException.class, () -> BrokerHubService.check(ANGEL, Map.of("api_key", "k", "client_code", "A123"), true)); // PIN missing
        assertThrows(TradeRakshakException.class, () -> BrokerHubService.check(ANGEL, Map.of("api_key", "k", "client_code", "A123", "pin", "12ab"), true));
        assertThrows(TradeRakshakException.class, () -> BrokerHubService.check(ANGEL, Map.of("api_key", "k", "client_code", "A123", "pin", "1234", "extra", "x"), true));
    }

    @Test
    void secretsAreEncryptedAndNeverReturned() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        SecretCipher cipher = mock(SecretCipher.class);
        when(cipher.encrypt(anyString())).thenAnswer(i -> "enc:" + Integer.toHexString(i.getArgument(0).hashCode()));
        BrokerHubService hub = spy(new BrokerHubService(jdbc, cipher, mock(AuditLog.class)));
        when(jdbc.queryForList(startsWith("SELECT code, status FROM broker"), eq("ANGEL_ONE"))).thenReturn(List.of(Map.of("code", "ANGEL_ONE", "status", "CONNECT_ONLY")));
        doReturn(ANGEL).when(hub).fields("ANGEL_ONE");
        when(jdbc.queryForObject(startsWith("INSERT INTO broker_connection"), eq(Long.class), any(), any(), any(), any(), any())).thenReturn(7L);

        com.traderakshak.entity.User u = new com.traderakshak.entity.User();
        u.setId(3L);
        hub.create(u, "ANGEL_ONE", "Mine", Map.of("api_key", "KEY-PLAIN", "client_code", "A123", "pin", "9876"));

        // The non-secret JSON holds the client code only; secrets went through the cipher into the vault.
        verify(jdbc).queryForObject(startsWith("INSERT INTO broker_connection"), eq(Long.class), eq(3L), any(), eq("ANGEL_ONE"), eq("Mine"),
            argThat((String json) -> json.contains("A123") && !json.contains("KEY-PLAIN") && !json.contains("9876")));
        verify(cipher).encrypt("KEY-PLAIN");
        verify(cipher).encrypt("9876");
        verify(jdbc, never()).update(startsWith("INSERT INTO secret_vault"), eq(7L), anyString(), eq("KEY-PLAIN"), any());
        assertThrows(TradeRakshakException.class, () -> hub.create(u, "DHAN", null, Map.of()));   // Dhan joins from its own screen
    }

    @Test
    void healthChips() {
        Timestamp past = Timestamp.valueOf(LocalDateTime.now().minusHours(1)), future = Timestamp.valueOf(LocalDateTime.now().plusHours(5));
        assertEquals("EXPIRED", BrokerHubService.health("OK", past, true));
        assertEquals("OK", BrokerHubService.health("OK", future, true));
        assertEquals("READY", BrokerHubService.health("OK", null, false));     // details complete, no adapter yet
        assertEquals("PAUSED", BrokerHubService.health("PAUSED", future, true));
        assertEquals("NOT_TESTED", BrokerHubService.health("NOT_TESTED", null, true));
    }

    @Test
    void staticIpMustBePublic() {
        assertTrue(BrokerHubService.validPublicIp("203.0.113.10"));
        assertTrue(BrokerHubService.validPublicIp("2001:db8::1"));
        assertFalse(BrokerHubService.validPublicIp("192.168.1.5"));
        assertFalse(BrokerHubService.validPublicIp("127.0.0.1"));
        assertFalse(BrokerHubService.validPublicIp("10.0.0.1"));
        assertFalse(BrokerHubService.validPublicIp("999.1.1.1"));
        assertFalse(BrokerHubService.validPublicIp("example.com"));
    }

    // ── Data Hub ──

    @Test
    void nseHeadingsAreRecognised() {
        assertEquals("trade_date", DataHubService.column("Date"));
        assertEquals("gross_purchase", DataHubService.column("BUY VALUE (Rs Crores)"));
        assertEquals("gross_sales", DataHubService.column("Sell Value"));
        assertEquals("net", DataHubService.column("NET VALUE"));
        assertEquals("category", DataHubService.column("CATEGORY"));
        assertNull(DataHubService.column("Remarks"));
        assertTrue(DataHubService.headerNote(List.of("CATEGORY", "DATE", "BUY VALUE", "SELL VALUE", "NET VALUE")).startsWith("NSE"));
    }

    @Test
    void rowsAreCheckedWithReasonsAnUploaderCanActOn() {
        Map<String, Object> ok = DataHubService.checkFii(Map.of("trade_date", "15-DEC-2025", "category", "FII/FPI *", "gross_purchase", "12,345.67",
            "gross_sales", "11000", "net", "1345.67"));
        assertEquals("2025-12-15", ok.get("trade_date"));
        assertEquals("FII", ok.get("category"));
        assertEquals(new BigDecimal("12345.67"), ok.get("gross_purchase"));
        assertThrows(IllegalArgumentException.class, () -> DataHubService.checkFii(Map.of("trade_date", "2025-12-15", "category", "Retail", "gross_purchase", "1", "gross_sales", "1")));
        assertThrows(IllegalArgumentException.class, () -> DataHubService.checkFii(Map.of("trade_date", "yesterday", "category", "DII", "gross_purchase", "1", "gross_sales", "1")));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> DataHubService.checkFii(Map.of("trade_date", "2025-12-15", "category", "DII",
            "gross_purchase", "100", "gross_sales", "50", "net", "40")));
        assertTrue(e.getMessage().contains("not purchase minus sales"));
        assertThrows(IllegalArgumentException.class, () -> DataHubService.checkFii(Map.of("trade_date", "2999-01-01", "category", "DII", "gross_purchase", "1", "gross_sales", "1")));
    }

    @Test
    void csvReaderHandlesQuotesAndTitleLines() {
        List<List<String>> rows = DataHubService.Csv.parse("﻿FII/DII Trading activity\r\nCATEGORY,DATE,BUY VALUE,SELL VALUE,NET VALUE\r\n\"FII/FPI *\",15-Dec-2025,\"12,345.67\",11000,1345.67\n");
        assertEquals(3, rows.size());
        assertEquals("12,345.67", rows.get(2).get(2));
    }

    @Test
    void theTableViewerOnlyOpensListedTables() {
        DataHubService hub = new DataHubService(mock(JdbcTemplate.class), mock(InstitutionalActivityService.class), mock(AuditLog.class));
        assertThrows(TradeRakshakException.class, () -> hub.table("users", 1));
        assertThrows(TradeRakshakException.class, () -> hub.table("broker_credentials", 1));
        assertThrows(TradeRakshakException.class, () -> hub.table("secret_vault", 1));
    }

    @Test
    void theRequesterCannotApproveTheirOwnCleanup() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DataHubService hub = new DataHubService(jdbc, mock(InstitutionalActivityService.class), mock(AuditLog.class));
        when(jdbc.queryForList(startsWith("SELECT id, action, target"), eq(5L))).thenReturn(List.of(Map.of("id", 5L, "action", "CLEANUP",
            "target", "institutional_activity", "params", "{\"from\":\"2025-01-01\",\"to\":\"2025-01-31\"}", "requested_by", 9L, "status", "PENDING")));
        com.traderakshak.entity.User me = new com.traderakshak.entity.User();
        me.setId(9L);
        TradeRakshakException e = assertThrows(TradeRakshakException.class, () -> hub.decide(me, 5L, true, null));
        assertEquals("HUB-043", e.getCode());
        verify(jdbc, never()).update(startsWith("DELETE"), any(), any());
    }
}
