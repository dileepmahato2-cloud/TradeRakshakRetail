package com.traderakshak.dto.request;
import jakarta.validation.constraints.*;
import lombok.Data;
@Data
public class RegisterRequest {
    @NotBlank private String name;
    @Email @NotBlank private String email;
    @NotBlank @Size(min = 8) private String password;
    private String mobile;
    @NotBlank private String pan;
    private boolean consent;
    /** Optional distributor referral code (design v5 section 13); ties this customer to one distributor. */
    @Size(max = 20) private String referralCode;
}
