package com.traderakshak.service.support;

import com.traderakshak.entity.User;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.support.SupportDeskService.Kind;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Phase 6: response clocks and who sees which ticket (design sections 5, 6 and 11). */
class SupportDeskTest {

    private static final LocalDate HOLIDAY = LocalDate.of(2026, 12, 25); // a Friday
    private final SupportSla sla = new SupportSla(d -> !d.equals(HOLIDAY));

    private static Instant ist(String t) { return LocalDateTime.parse(t).atZone(SupportSla.IST).toInstant(); }

    @Test
    void p1RunsAroundTheClock() {
        assertEquals(ist("2026-12-19T23:15:00"), sla.add(ist("2026-12-19T23:00:00"), 15, true)); // Saturday night
    }

    @Test
    void businessMinutesSkipEveningsWeekendsAndHolidays() {
        // Thursday 17:00 + 4 business hours: 1 h on Thursday, then Friday is a holiday, weekend, Monday 09:00 + 3 h.
        assertEquals(ist("2026-12-28T12:00:00"), sla.add(ist("2026-12-24T17:00:00"), 240, false));
        // Raised on Saturday: the clock starts Monday 09:00.
        assertEquals(ist("2026-12-21T09:30:00"), sla.add(ist("2026-12-19T10:00:00"), 30, false));
        // Before opening: starts at 09:00 the same day.
        assertEquals(ist("2026-12-22T09:30:00"), sla.add(ist("2026-12-22T07:00:00"), 30, false));
    }

    @Test
    void betweenCountsOnlyBusinessMinutes() {
        assertEquals(60 + 180, sla.between(ist("2026-12-24T17:00:00"), ist("2026-12-28T12:00:00"), false));
        assertEquals(-240, sla.between(ist("2026-12-28T12:00:00"), ist("2026-12-24T17:00:00"), false));
        assertEquals(SupportSla.DAY_MINUTES, sla.between(ist("2026-12-22T09:00:00"), ist("2026-12-22T18:00:00"), false));
    }

    @Test
    void impactSuggestsPriority() {
        assertEquals("P1", SupportSla.suggestPriority("MANY_BLOCKED"));
        assertEquals("P1", SupportSla.suggestPriority("SECURITY"));
        assertEquals("P2", SupportSla.suggestPriority("BLOCKED"));
        assertEquals("P3", SupportSla.suggestPriority("WORKAROUND"));
        assertEquals("P4", SupportSla.suggestPriority("COSMETIC"));
    }

    private SupportDeskService service(Set<String> perms) {
        PermissionService p = mock(PermissionService.class);
        when(p.of(any())).thenReturn(perms);
        return new SupportDeskService(null, p, null, null, null);
    }

    private static User user(long id, String role, Long inst) {
        User u = new User();
        u.setId(id);
        u.setRoleCode(role);
        u.setInstitutionId(inst);
        return u;
    }

    @Test
    void aStudentSeesOnlyTheirOwnTickets() {
        List<Object> args = new ArrayList<>();
        assertEquals("t.user_id = ?", service(Set.of()).scope(user(7, "STUDENT", 3L), Kind.ISSUE, false, args));
        assertEquals(List.of(7), args);
    }

    @Test
    void anInstituteAdminSeesTheInstituteAndAFacilitatorTheirStudents() {
        List<Object> a = new ArrayList<>();
        assertEquals("t.institution_id = ?", service(Set.of()).scope(user(5, "INSTITUTE", 3L), Kind.FEEDBACK, false, a));
        assertEquals(List.of(3), a);
        List<Object> f = new ArrayList<>();
        assertTrue(service(Set.of()).scope(user(6, "FACILITATOR", 3L), Kind.ISSUE, false, f).contains("parent_user_id"));
    }

    @Test
    void eachDeskSeesOnlyItsOwnQueue() {
        SupportDeskService issueDesk = service(Set.of(SupportDeskService.ISSUE_DESK));
        User staff = user(9, "STAFF", 1L);
        assertEquals("TRUE", issueDesk.scope(staff, Kind.ISSUE, false, new ArrayList<>()));
        assertEquals("t.user_id = ?", issueDesk.scope(staff, Kind.FEEDBACK, false, new ArrayList<>()), "the issue desk must not open feedback");
        SupportException e = assertThrows(SupportException.class, () -> issueDesk.feedbackDesk(staff));
        assertEquals(403, e.getStatus());
        SupportException e2 = assertThrows(SupportException.class, () -> service(Set.of(SupportDeskService.FEEDBACK_DESK)).issueDesk(staff));
        assertEquals(403, e2.getStatus());
    }

    @Test
    void flowsRefuseSkippedSteps() {
        assertTrue(SupportDeskService.ISSUE_FLOW.get("NEW").contains("ASSIGNED"));
        assertFalse(SupportDeskService.ISSUE_FLOW.get("CLOSED").contains("IN_PROGRESS"));
        assertFalse(SupportDeskService.FEEDBACK_FLOW.get("SUBMITTED").contains("RELEASED"));
        assertTrue(SupportDeskService.FEEDBACK_FLOW.get("UNDER_REVIEW").contains("DECLINED"));
    }

    @Test
    void reopenOnlyWithinSevenDaysOfResolution() {
        String now = LocalDateTime.now(SupportSla.IST).withNano(0).toString().replace('T', ' ');
        String old = LocalDateTime.now(SupportSla.IST).minusDays(8).withNano(0).toString().replace('T', ' ');
        assertTrue(SupportDeskService.canReopen(Map.of("status", "RESOLVED", "resolved_at", now)));
        assertFalse(SupportDeskService.canReopen(Map.of("status", "RESOLVED", "resolved_at", old)));
        assertFalse(SupportDeskService.canReopen(Map.of("status", "IN_PROGRESS", "resolved_at", now)));
    }
}
