package com.traderakshak.service;

import com.traderakshak.entity.User;
import com.traderakshak.security.PermissionService;
import com.traderakshak.security.SecretCipher;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** SEBI-SECURITY-AUDIT.md B6, as changed by the owner on 18 Dec 2026: while two-factor is switched on, a money login must use it;
 *  the Super Admin's OFF switch turns it off for everyone. */
class TwoFactorMoneyLoginTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final AppConfigService config = mock(AppConfigService.class);
    private final PermissionService perms = mock(PermissionService.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<PermissionService> provider = mock(ObjectProvider.class);
    private final TwoFactorService tf;

    TwoFactorMoneyLoginTest() {
        when(provider.getIfAvailable()).thenReturn(perms);
        when(jdbc.queryForList(anyString(), eq(Long.class))).thenReturn(List.of());   // nobody has two-factor on
        tf = new TwoFactorService(jdbc, mock(SecretCipher.class), mock(PasswordEncoder.class), config, mock(AuditLog.class), provider);
    }

    private User login(long id, String role, boolean realOrders) {
        User u = new User();
        u.setId(id);
        u.setRoleCode(role);
        when(perms.can(u, "real_trading.create")).thenReturn(realOrders);
        when(perms.can(u, "broker.edit")).thenReturn(false);
        return u;
    }

    private void mode(String m) { when(config.getString(eq(TwoFactorService.MODE_KEY), anyString())).thenReturn(m); }

    @Test
    void aMoneyLoginIsBlockedEvenWhenTheModeOnlyPrompts() {
        mode("PROMPT");
        User staff = login(1, "STAFF", true);
        assertTrue(tf.moneyLogin(staff));
        assertTrue(tf.setupRequired(staff));
        assertTrue(tf.blocking(staff));
    }

    @Test
    void offIsAMasterSwitchEvenForMoneyLogins() {
        mode("OFF");
        User admin = login(2, "ADMIN", true);
        assertFalse(tf.required(admin));
        assertFalse(tf.setupRequired(admin));
        assertFalse(tf.blocking(admin));
        assertFalse(tf.asks(2L), "nobody is asked for a code while it is off");
    }

    @Test
    void noSettingMeansOff() {
        assertEquals("OFF", tf.mode());
        assertFalse(tf.blocking(login(6, "SUPER_ADMIN", true)));
    }

    @Test
    void onlyTheSuperAdminSwitchesIt() {
        User admin = login(7, "ADMIN", true);
        admin.setUserType("admin");
        assertThrows(org.springframework.security.access.AccessDeniedException.class, () -> tf.setMode(admin, "ENFORCE"));
        User superAdmin = login(8, "SUPER_ADMIN", true);
        superAdmin.setUserType("super_admin");
        assertEquals("PROMPT", tf.setMode(superAdmin, "prompt"));
        verify(config).setValue(eq(TwoFactorService.MODE_KEY), eq("PROMPT"), eq("SECURITY"), eq("STRING"), eq(8L));
        assertThrows(com.traderakshak.exception.TradeRakshakException.class, () -> tf.setMode(superAdmin, "MAYBE"));
    }

    @Test
    void anEmployeeWithoutRealMoneyFollowsTheMode() {
        mode("PROMPT");
        User staff = login(3, "STAFF", false);
        assertTrue(tf.setupRequired(staff));
        assertFalse(tf.blocking(staff), "PROMPT asks but does not block");
        mode("OFF");
        assertFalse(tf.required(staff));
    }

    @Test
    void retailAndStudentsAreNeverForced() {
        mode("ENFORCE");
        assertFalse(tf.blocking(login(4, "RETAIL", true)));
        assertFalse(tf.blocking(login(5, "STUDENT", false)));
    }
}
