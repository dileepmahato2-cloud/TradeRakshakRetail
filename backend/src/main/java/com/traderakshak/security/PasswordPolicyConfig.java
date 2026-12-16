package com.traderakshak.security;

import com.traderakshak.service.AppConfigService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Carries the System Settings switch for the online breached-password check into {@link PasswordPolicy}. */
@Component
public class PasswordPolicyConfig {

    private final AppConfigService config;

    public PasswordPolicyConfig(AppConfigService config) {
        this.config = config;
        refresh();
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    public void refresh() {
        try {
            PasswordPolicy.onlineCheck = config.getBoolean("security.password.breach_check_online", false);
        } catch (Exception e) {
            PasswordPolicy.onlineCheck = false;
        }
    }
}
