package com.traderakshak.service;

import com.traderakshak.entity.User;
import com.traderakshak.service.DataLagService.Cutoff;
import com.traderakshak.service.DataLagService.Mode;
import com.traderakshak.service.DataLagService.Scope;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Set;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DataLagServiceTest {

    private static final Predicate<LocalDate> WEEKDAYS =
        d -> d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY;

    private static User user(String type, long institute) {
        User u = User.builder().userType(type).role(type).institutionId(institute).status("active").build();
        u.setId(7L);
        return u;
    }

    @Test
    void scopeComesFromTheAccount() {
        assertEquals(Scope.PLATFORM, DataLagService.scopeOf(user("super_admin", 1)));
        assertEquals(Scope.PLATFORM, DataLagService.scopeOf(user("platform_admin", 1)));
        assertEquals(Scope.PLATFORM, DataLagService.scopeOf(user("paid_subscriber", 1)));      // retail
        assertEquals(Scope.PLATFORM, DataLagService.scopeOf(user("support_executive", 1)));    // platform staff
        assertEquals(Scope.INSTITUTE, DataLagService.scopeOf(user("institution_admin", 1)));   // role alone is enough
        assertEquals(Scope.INSTITUTE, DataLagService.scopeOf(user("trainer", 1)));
        assertEquals(Scope.INSTITUTE, DataLagService.scopeOf(user("paid_subscriber", 5)));     // student of institute 5
        assertEquals(Scope.INSTITUTE, DataLagService.scopeOf(user("support_executive", 5)));   // anyone with an institute
        assertEquals(Scope.INSTITUTE, DataLagService.scopeOf(null));                           // unknown: the stricter answer
    }

    @Test
    void storedRoleCodeWins() {
        User u = user("paid_subscriber", 5);
        u.setRoleCode("STUDENT");
        assertEquals(Scope.INSTITUTE, DataLagService.scopeOf(u));
        User r = user("paid_subscriber", 1);
        r.setRoleCode("RETAIL");
        assertEquals(Scope.PLATFORM, DataLagService.scopeOf(r));
    }

    @Test
    void designExampleOf15December() {
        // Design 7.4: on 15 Dec 2026 an institute student can test up to Friday 13 November 2026.
        Cutoff c = DataLagService.compute(Scope.INSTITUTE, 30, LocalDate.of(2026, 12, 15), true, true, WEEKDAYS);
        assertEquals(LocalDate.of(2026, 11, 14), c.cutOff());
        assertEquals(LocalDate.of(2026, 11, 13), c.asOf());
        assertEquals(Mode.DELAYED, c.mode());
        assertFalse(c.live());
    }

    @Test
    void holidayOnTheCutOffWalksBack() {
        LocalDate holiday = LocalDate.of(2026, 11, 13);
        Cutoff c = DataLagService.compute(Scope.INSTITUTE, 30, LocalDate.of(2026, 12, 15), false, true,
            d -> WEEKDAYS.test(d) && !d.equals(holiday));
        assertEquals(LocalDate.of(2026, 11, 12), c.asOf());
    }

    @Test
    void platformIsLiveInSessionAndCloseAfter() {
        LocalDate monday = LocalDate.of(2026, 12, 14);
        Cutoff live = DataLagService.compute(Scope.PLATFORM, 0, monday, true, true, WEEKDAYS);
        assertEquals(Mode.LIVE, live.mode());
        assertEquals(monday, live.asOf());
        assertEquals(monday, live.cutOff());

        Cutoff evening = DataLagService.compute(Scope.PLATFORM, 0, monday, false, true, WEEKDAYS);
        assertEquals(Mode.CLOSE, evening.mode());
        assertEquals(monday, evening.asOf());

        Cutoff early = DataLagService.compute(Scope.PLATFORM, 0, monday, false, false, WEEKDAYS);
        assertEquals(LocalDate.of(2026, 12, 11), early.asOf());   // before 09:15: Friday's close

        Cutoff sunday = DataLagService.compute(Scope.PLATFORM, 0, LocalDate.of(2026, 12, 13), false, true, WEEKDAYS);
        assertEquals(LocalDate.of(2026, 12, 11), sunday.asOf());
    }

    @Test
    void instituteLagNeverBelowThirtyWhateverTheRowSays() {
        AppConfigService config = mock(AppConfigService.class);
        when(config.getInt(eq(DataLagService.KEY_INSTITUTE), anyInt())).thenReturn(5);
        when(config.getInt(eq(DataLagService.KEY_PLATFORM), anyInt())).thenReturn(-3);
        DataLagService s = new DataLagService(config, mock(MarketCalendarService.class), null);
        assertEquals(30, s.instituteLagDays());
        assertEquals(0, s.platformLagDays());
    }

    @Test
    void onlyASuperAdminChangesOnlyThePlatformValue() {
        AppConfigService config = mock(AppConfigService.class);
        when(config.getInt(eq(DataLagService.KEY_INSTITUTE), anyInt())).thenReturn(30);
        DataLagService s = new DataLagService(config, mock(MarketCalendarService.class), null);
        assertThrows(AccessDeniedException.class, () -> s.update(user("platform_admin", 1), null, 1, "x", "ip"));
        assertThrows(AccessDeniedException.class, () -> s.update(user("institution_admin", 5), null, 1, "x", "ip"));
        User owner = user("super_admin", 1);
        assertThrows(IllegalArgumentException.class, () -> s.update(owner, 29, null, "x", "ip"));   // below the SEBI floor
        assertThrows(IllegalArgumentException.class, () -> s.update(owner, 45, null, "x", "ip"));   // institute value is locked
        assertThrows(IllegalArgumentException.class, () -> s.update(owner, 45, 0, "x", "ip"));
        assertThrows(IllegalArgumentException.class, () -> s.update(owner, null, -1, "x", "ip"));
        assertThrows(IllegalArgumentException.class, () -> s.update(owner, null, null, "x", "ip"));
        assertThrows(IllegalArgumentException.class, () -> s.update(owner, null, 1, "x", "ip"));     // reason too short
        assertThrows(IllegalArgumentException.class, () -> s.update(owner, null, 1, "   ", "ip"));   // no reason
        assertThrows(IllegalArgumentException.class, () -> s.update(owner, null, 1, null, "ip"));
        verify(config, never()).updateLockedSetting(any(), any(), any(), any(), any());

        s.update(owner, null, 1, "audit", "ip");
        verify(config).updateLockedSetting(DataLagService.KEY_PLATFORM, "1", owner, "audit", "ip");
        verify(config, never()).updateLockedSetting(eq(DataLagService.KEY_INSTITUTE), any(), any(), any(), any());
    }

    @Test
    void liveRefusedToInstituteScope() {
        assertThrows(AccessDeniedException.class, () -> DataLagService.requireLive(user("paid_subscriber", 5)));
        assertThrows(AccessDeniedException.class, () -> DataLagService.requireLive(user("trainer", 1)));
        assertThrows(AccessDeniedException.class, () -> DataLagService.requireLive(null));
        for (String t : Set.of("super_admin", "platform_admin", "paid_subscriber"))
            assertDoesNotThrow(() -> DataLagService.requireLive(user(t, 1)), t);
    }

    @Test
    void platformReadsAreNotLogged() {
        org.springframework.jdbc.core.JdbcTemplate jdbc = mock(org.springframework.jdbc.core.JdbcTemplate.class);
        DataLagService s = new DataLagService(mock(AppConfigService.class), mock(MarketCalendarService.class), jdbc);
        User retail = user("paid_subscriber", 1);
        s.recordRead(retail, "dashboard",
            DataLagService.compute(Scope.PLATFORM, 0, LocalDate.of(2026, 12, 14), true, true, WEEKDAYS));
        verifyNoInteractions(jdbc);

        User student = user("paid_subscriber", 5);
        s.recordRead(student, "dashboard",
            DataLagService.compute(Scope.INSTITUTE, 30, LocalDate.of(2026, 12, 15), true, true, WEEKDAYS));
        verify(jdbc).update(startsWith("INSERT INTO data_use_log"), eq(7L), eq(5L), any(), eq("dashboard"), eq(30),
            eq(java.sql.Date.valueOf(LocalDate.of(2026, 11, 14))));
    }

    @Test
    void aPriceExactlyThirtyDaysOldIsNotServed() {
        // Wednesday 16 Dec: Monday 16 Nov is exactly 30 days back, inside "the preceding thirty days".
        Cutoff c = DataLagService.compute(Scope.INSTITUTE, 30, LocalDate.of(2026, 12, 16), true, true, WEEKDAYS);
        assertEquals(LocalDate.of(2026, 11, 15), c.cutOff());
        assertEquals(LocalDate.of(2026, 11, 13), c.asOf());
    }
}
