package com.traderakshak.service;

import com.traderakshak.entity.User;
import com.traderakshak.exception.TradeRakshakException;
import com.traderakshak.repository.UserRepository;
import com.traderakshak.security.PermissionService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Account status (design 4): reasons, last-admin protection, 30-day restore, history. */
class AccountStatusServiceTest {

    private final UserRepository users = mock(UserRepository.class);
    private final UserAccessService access = mock(UserAccessService.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final AccountStatusService svc = new AccountStatusService(users, access, mock(PermissionService.class), jdbc, mock(AuditLog.class));

    private static User u(long id, String type, String status, long inst) {
        User x = new User();
        x.setId(id); x.setUserType(type); x.setStatus(status); x.setInstitutionId(inst);
        return x;
    }

    @Test
    void everyChangeNeedsAReasonAndIsRecorded() {
        User actor = u(1, "super_admin", "active", 1), target = u(2, "paid_subscriber", "active", 1);
        when(access.require(actor, 2L)).thenReturn(target);
        assertThrows(TradeRakshakException.class, () -> svc.change(actor, 2L, "suspended", ""));
        assertThrows(TradeRakshakException.class, () -> svc.change(actor, 2L, "suspended", "no"));
        svc.change(actor, 2L, "suspended", "Unpaid for two months");
        assertEquals("suspended", target.getStatus());
        verify(jdbc).update(startsWith("INSERT INTO account_status_history"), eq(2L), eq("active"), eq("suspended"), eq("Unpaid for two months"), eq(1L));
        verify(jdbc).update(startsWith("UPDATE broker_connections"), eq("PAUSED"), eq(2L));   // suspending pauses the broker link
        assertThrows(TradeRakshakException.class, () -> svc.change(actor, 2L, "deleted", "use delete instead"));
    }

    @Test
    void theLastSuperAdminAndYourOwnLoginCannotBeSwitchedOff() {
        User actor = u(1, "super_admin", "active", 1), other = u(3, "super_admin", "active", 1);
        when(access.require(actor, 1L)).thenReturn(actor);
        when(access.require(actor, 3L)).thenReturn(other);
        assertThrows(TradeRakshakException.class, () -> svc.change(actor, 1L, "inactive", "testing own switch-off"));
        when(access.otherActiveSuperAdmin(3L)).thenReturn(false);
        TradeRakshakException e = assertThrows(TradeRakshakException.class, () -> svc.delete(actor, 3L, "remove the owner"));
        assertEquals("USR-009", e.getCode());
    }

    @Test
    void theLastActiveInstituteAdminIsProtected() {
        User actor = u(1, "super_admin", "active", 1), admin = u(5, "institution_admin", "active", 7);
        admin.setRoleCode("INSTITUTE");
        when(access.require(actor, 5L)).thenReturn(admin);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq("INSTITUTE"), eq(7L), eq(5L))).thenReturn(0);
        assertThrows(TradeRakshakException.class, () -> svc.change(actor, 5L, "suspended", "misuse of seats"));
    }

    @Test
    void restoreWorksForThirtyDaysThenStops() {
        User actor = u(1, "super_admin", "active", 1), gone = u(4, "paid_subscriber", "deleted", 1);
        when(access.require(actor, 4L)).thenReturn(gone);
        when(jdbc.queryForMap(anyString(), eq(4L))).thenReturn(Map.of("deleted_at", Timestamp.valueOf(LocalDateTime.now().minusDays(29)),
            "status_before_delete", "inactive"));
        svc.restore(actor, 4L, "Deleted by mistake");
        assertEquals("inactive", gone.getStatus());   // back to what it was

        gone.setStatus("deleted");
        when(jdbc.queryForMap(anyString(), eq(4L))).thenReturn(Map.of("deleted_at", Timestamp.valueOf(LocalDateTime.now().minusDays(31)),
            "status_before_delete", "active"));
        TradeRakshakException e = assertThrows(TradeRakshakException.class, () -> svc.restore(actor, 4L, "Too late now"));
        assertEquals("ACC-005", e.getCode());
    }

    @Test
    void oldBlockedReadsAsSuspended() {
        assertEquals("suspended", AccountStatusService.norm("Blocked"));
        assertEquals("active", AccountStatusService.norm(" ACTIVE "));
    }
}
