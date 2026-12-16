package com.traderakshak.dto.response;
import lombok.*;
@Data @Builder
public class AuthResponse {
    private String token;
    private String refreshToken;
    private String trUserId;
    private String name;
    private String email;
    private String username;
    private boolean mustChangePassword;
    private String role;
    private String userType;       // NEW: full hierarchy type
    private int    hierarchyLevel; // NEW: numeric level
    private String plan;
    private String planExpiry;
    private String planStatus;
    private String sebiDisclaimer;
    // Two-factor (design v5, section 3): the second sign-in step, or a reminder to set it up.
    private boolean mfaRequired;
    private String  mfaTicket;
    private boolean mfaSetupRequired;
    private String  mfaMode;
}
