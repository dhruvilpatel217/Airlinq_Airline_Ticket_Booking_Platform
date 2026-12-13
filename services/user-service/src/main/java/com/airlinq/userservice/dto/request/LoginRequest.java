package com.airlinq.userservice.dto.request;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import lombok.Getter;
import lombok.Setter;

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

    public String identifier() {
        return email != null && !email.isBlank() ? email : username;
    }
}
