package com.airlinq.airlineservice.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CreateAirlineRequest {

    @NotBlank(message = "Name is required")
    private String name;

    @NotBlank(message = "Code is required")
    @Pattern(regexp = "^[A-Za-z0-9]{2}$", message = "Code must be 2 characters")
    private String code;

    @Pattern(regexp = "^[A-Za-z]{3}$", message = "ICAO code must be 3 letters")
    private String icaoCode;

    @NotBlank(message = "Contact email is required")
    @Email(message = "Contact email must be valid")
    private String contactEmail;

    @NotBlank(message = "Contact phone is required")
    private String contactPhone;

    @NotBlank(message = "Country code is required")
    @Pattern(regexp = "^[A-Za-z]{2}$", message = "Country code must be 2 letters")
    private String countryCode;

    private String logoUrl;
    private String description;
}
