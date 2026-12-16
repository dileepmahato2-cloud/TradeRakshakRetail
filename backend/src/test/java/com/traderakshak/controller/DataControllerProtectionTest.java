package com.traderakshak.controller;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Backend Data Tables may not download, upload into or clean logins, permissions, secrets or audit trails. */
class DataControllerProtectionTest {

    @Test
    void systemTablesAreProtected() {
        for (String t : new String[]{"users", "USERS", "institutions", "acl_roles", "acl_user_permissions", "acl_mode", "acl_anything_new",
                "application_settings", "config_audit_log", "broker_credentials", "broker_connections", "broker_sessions",
                "password_reset_tokens", "audit_log", "login_activity", "user_management_audit", "data_use_log", "flyway_schema_history"})
            assertTrue(DataController.isProtectedCleanTable(t), t);
        assertTrue(DataController.isProtectedCleanTable(null));
        assertTrue(DataController.isProtectedCleanTable(""));
    }

    @Test
    void marketDataTablesAreNot() {
        for (String t : new String[]{"stock_master", "broker_market_candles", "broker_index_candles", "index_data", "market_holidays"})
            assertFalse(DataController.isProtectedCleanTable(t), t);
    }
}
