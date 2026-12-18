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

/** SEBI-SECURITY-AUDIT.md B6: a company login that can move real money must use two-factor, whatever the mode. */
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
    void aMoneyLoginIsBlockedEvenWhenTheModeIsOff() {
        mode("OFF");
        User admin = login(2, "ADMIN", true);
        assertTrue(tf.required(admin));
        assertTrue(tf.blocking(admin));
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
