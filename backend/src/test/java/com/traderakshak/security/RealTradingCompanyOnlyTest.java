package com.traderakshak.security;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Real orders, broker connections and Auto Buy & Sell: Super Admin, Admin and Employee (STAFF) only. */
class RealTradingCompanyOnlyTest {

    @Test
    void onlyCompanyRolesMayHoldRealTrading() {
        for (String r : List.of("SUPER_ADMIN", "ADMIN", "STAFF")) assertTrue(PermissionService.realTradingRole(r), r);
        for (String r : List.of("RETAIL", "INSTITUTE", "FACILITATOR", "STUDENT", "DISTRIBUTOR", "")) assertFalse(PermissionService.realTradingRole(r), r);
        assertEquals(java.util.Set.of("real_trading", "broker", "auto_trade"), PermissionService.REAL_TRADING_MODULES);
    }

    @Test
    void theMigrationRemovesStoredGrantsFromOtherRoles() throws Exception {
        String sql = Files.readString(Path.of("src/main/resources/db/migration/postgresql/V121__real_trading_company_only.sql"));
        assertTrue(sql.contains("NOT IN ('SUPER_ADMIN', 'ADMIN', 'STAFF')"));
        for (String t : List.of("acl_role_permissions", "acl_user_permissions", "acl_institute_permissions", "user_trading_permissions"))
            assertTrue(sql.contains(t), t);
    }

    @Test
    void employeesGetRealTradingButNotAutoBuySell() throws Exception {
        String sql = Files.readString(Path.of("src/main/resources/db/migration/postgresql/V122__employee_real_trading.sql"));
        assertTrue(sql.contains("'STAFF'"));
        assertTrue(sql.contains("'real_trading'") && sql.contains("'broker'") && sql.contains("'trading'"));
        assertFalse(sql.contains("auto_trade'"), "Auto Buy & Sell stays with Admins");
    }
}
