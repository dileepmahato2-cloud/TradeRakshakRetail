package com.traderakshak.dto.request;
import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.*;
import lombok.Data;
@Data
public class LoginRequest {
    /** The email or the sign-in name. */
    @NotBlank @JsonAlias("login") private String email;
    @NotBlank private String password;
    /** The card chosen on the sign-in page: ADMIN, RETAIL or INSTITUTE. Not checked when left out. */
    private String loginType;
    /** R3: SEBI disclaimer consent is mandatory */
    private boolean consent;
}
