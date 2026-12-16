package com.traderakshak.security;

import com.traderakshak.entity.User;
import com.traderakshak.exception.TradeRakshakException;
import com.traderakshak.service.AuditLog;
import org.junit.jupiter.api.Test;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Phase 3: two-factor codes, password rules and the institute ceiling. */
class Phase3SecurityTest {

    // ── TOTP (RFC 6238 appendix B, SHA-1 key "12345678901234567890") ──

    private static final String RFC_SECRET = Totp.base32("12345678901234567890".getBytes(StandardCharsets.US_ASCII));

    @Test
    void totpMatchesTheRfcVectors() {
        // 8-digit vectors 94287082, 07081804, 89005924 → last 6 digits.
        assertEquals("287082", Totp.code(Totp.unbase32(RFC_SECRET), Totp.stepAt(59)));
        assertEquals("081804", Totp.code(Totp.unbase32(RFC_SECRET), Totp.stepAt(1111111109)));
        assertEquals("005924", Totp.code(Totp.unbase32(RFC_SECRET), Totp.stepAt(1234567890)));
    }

    @Test
    void totpAcceptsOneStepEitherSideAndRefusesReplay() {
        long t = 1234567890;
        String code = Totp.code(Totp.unbase32(RFC_SECRET), Totp.stepAt(t));
        assertEquals(Totp.stepAt(t), Totp.verify(RFC_SECRET, code, t + 30, null));      // phone one step behind
        assertEquals(-1, Totp.verify(RFC_SECRET, code, t + 90, null));                   // three steps: refused
        assertEquals(-1, Totp.verify(RFC_SECRET, code, t, Totp.stepAt(t)));              // already used
        assertEquals(-1, Totp.verify(RFC_SECRET, "12345", t, null));
        assertEquals(-1, Totp.verify(RFC_SECRET, "abcdef", t, null));
    }

    @Test
    void base32RoundTrips() {
        byte[] b = new byte[20];
        new Random(7).nextBytes(b);
        assertArrayEquals(b, Totp.unbase32(Totp.base32(b)));
        assertEquals(32, Totp.newSecret().length());
        assertTrue(Totp.otpauthUri("TradeRakshak", "a b@x.in", "ABC").startsWith("otpauth://totp/TradeRakshak:a%20b%40x.in?secret=ABC"));
    }

    // ── Password rules (NIST SP 800-63B-4) ──

    @Test
    void passwordLengthDependsOnTwoFactor() {
        assertThrows(TradeRakshakException.class, () -> PasswordPolicy.check("short pass 1", false));   // 12 < 15
        assertEquals("short pass 1", PasswordPolicy.check("short pass 1", true));                     // 8 is enough with MFA
        assertEquals("correct horse battery", PasswordPolicy.check("correct horse battery", false));  // no symbols required
        assertThrows(TradeRakshakException.class, () -> PasswordPolicy.check("a".repeat(129), true));
        assertEquals(64, PasswordPolicy.check("x1y2".repeat(16), true).length());                     // 64 accepted
    }

    @Test
    void commonRepeatedAndPersonalPasswordsAreRefused() {
        assertThrows(TradeRakshakException.class, () -> PasswordPolicy.check("Password123", true));
        assertThrows(TradeRakshakException.class, () -> PasswordPolicy.check("Admin@123", true));
        assertThrows(TradeRakshakException.class, () -> PasswordPolicy.check("aaaaaaaaaaaaaaaa", false));
        assertThrows(TradeRakshakException.class, () -> PasswordPolicy.check("ravi.kumar2024", true, "ravi.kumar2024@x.in"));
        assertThrows(TradeRakshakException.class, () -> PasswordPolicy.check(null, true));
    }

    // ── Institute ceiling ──

    /** A PermissionService over fixed rows: role grants, user overrides and institute ceilings. */
    private static PermissionService service(Map<String, Set<String>> roles, Map<Long, Set<String>> ceilings) {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        String[][] perms = {{"dashboard.view", "dashboard"}, {"journal.view", "journal"}, {"journal.create", "journal"},
                            {"trading.view", "trading"}, {"users.view", "users"}};
        doAnswer((InvocationOnMock inv) -> {
            String sql = inv.getArgument(0);
            RowCallbackHandler h = inv.getArgument(1);
            List<Object[]> rows = new ArrayList<>();
            if (sql.startsWith("SELECT code,module")) {
                int i = 0;
                for (String[] p : perms) rows.add(new Object[]{p[0], p[1], p[1], p[0].substring(p[0].indexOf('.') + 1), p[0].equals("users.view"), i++});
            } else if (sql.contains("acl_role_permissions")) {
                roles.forEach((r, cs) -> cs.forEach(c -> rows.add(new Object[]{r, c})));
            } else if (sql.contains("acl_institute_permissions")) {
                ceilings.forEach((id, cs) -> cs.forEach(c -> rows.add(new Object[]{id, c})));
            }
            for (Object[] row : rows) {
                ResultSet rs = mock(ResultSet.class);
                for (int k = 0; k < row.length; k++) {
                    Object v = row[k];
                    when(rs.getString(k + 1)).thenReturn(String.valueOf(v));
                    if (v instanceof Number n) { when(rs.getLong(k + 1)).thenReturn(n.longValue()); when(rs.getInt(k + 1)).thenReturn(n.intValue()); }
                    if (v instanceof Boolean b) when(rs.getBoolean(k + 1)).thenReturn(b);
                }
                h.processRow(rs);
            }
            return null;
        }).when(jdbc).query(anyString(), any(RowCallbackHandler.class));
        when(jdbc.queryForList(anyString())).thenReturn(List.of());   // acl_mode: not LOG
        return new PermissionService(jdbc, mock(AuditLog.class));
    }

    private static User user(long id, String role, long institute) {
        User u = new User();
        u.setId(id);
        u.setRoleCode(role);
        u.setInstitutionId(institute);
        return u;
    }

    @Test
    void theCeilingCutsInstituteLoginsAndOnlyThem() {
        Map<String, Set<String>> roles = Map.of("STUDENT", Set.of("dashboard.view", "journal.view", "journal.create"),
                                                "RETAIL", Set.of("dashboard.view", "journal.view", "journal.create"));
        PermissionService s = service(roles, Map.of(5L, Set.of("dashboard.view", "journal.view")));
        assertEquals(Set.of("dashboard.view", "journal.view"), s.of(user(1, "STUDENT", 5)));                  // capped
        assertEquals(Set.of("dashboard.view", "journal.view", "journal.create"), s.of(user(2, "STUDENT", 6)));  // no ceiling set
        assertEquals(Set.of("dashboard.view", "journal.view", "journal.create"), s.of(user(3, "RETAIL", 5)));   // not an institute role
    }

    @Test
    void anInstituteAdminCannotPassOnWhatTheInstituteDoesNotHold() {
        Map<String, Set<String>> roles = Map.of("INSTITUTE", Set.of("dashboard.view", "journal.view", "journal.create", "trading.view"),
                                                "STUDENT", Set.of("dashboard.view"));
        PermissionService s = service(roles, Map.of(5L, Set.of("dashboard.view", "journal.view", "journal.create")));
        User admin = user(10, "INSTITUTE", 5), student = user(11, "STUDENT", 5), outsider = user(12, "STUDENT", 6);
        TradeRakshakException e = assertThrows(TradeRakshakException.class,
            () -> s.saveUserWithinInstitute(admin, student, Map.of("trading.view", true)));   // admin's role has it, the institute does not
        assertTrue(e.getMessage().contains("not held by your institute"));
        assertThrows(RuntimeException.class, () -> s.saveUserWithinInstitute(admin, outsider, Map.of("journal.view", true)));
        assertThrows(RuntimeException.class, () -> s.saveUserWithinInstitute(student, student, Map.of("journal.view", true)));
        assertDoesNotThrow(() -> s.saveUserWithinInstitute(admin, student, Map.of("journal.view", true, "dashboard.view", false)));
    }
}
