package com.airlinq.userservice.dto.request;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import lombok.Getter;
import lombok.Setter;

/**
 * Log in with EITHER email OR username (plus password).
 * Existing clients that send {"email", "password"} keep working unchanged.
 */
@Getter
@Setter
public class LoginRequest {

    private String email;

    private String username;

    @NotBlank(message = "Password is required")
    private String password;

    @AssertTrue(message = "Email or username is required")
    public boolean isIdentifierPresent() {
        return (email != null && !email.isBlank()) || (username != null && !username.isBlank());
    }

    /** The value to look the account up by: email if given, otherwise username. */
    public String identifier() {
        return email != null && !email.isBlank() ? email : username;
    }
}
