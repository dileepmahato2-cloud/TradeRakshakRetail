package com.traderakshak.exception;

import com.traderakshak.config.AppProperties;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import static org.assertj.core.api.Assertions.assertThat;

/** The two-factor gate's refusal must reach the screen with its own code, or the screen cannot open the set-up page. */
class AccessDeniedCodeTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler(new AppProperties());

    @Test
    void twoFactorGateKeepsItsCode() {
        var res = handler.handleAccessDenied(new AccessDeniedException("Set up two-factor sign-in first (MFA-SETUP)."));
        assertThat(res.getStatusCode().value()).isEqualTo(403);
        assertThat(res.getBody()).containsEntry("error", "MFA-SETUP");
    }

    @Test
    void otherRefusalsStayGeneric() {
        var res = handler.handleAccessDenied(new AccessDeniedException("no"));
        assertThat(res.getBody()).containsEntry("error", "AUTH-403");
    }
}
