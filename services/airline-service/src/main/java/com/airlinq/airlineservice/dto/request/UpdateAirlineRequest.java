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
public class UpdateAirlineRequest {

    @NotBlank(message = "Name is required")
    private String name;

    @Email(message = "Contact email must be valid")
    private String contactEmail;

    @Pattern(regexp = "^[A-Za-z]{2}$", message = "Country code must be 2 letters")
    private String countryCode;

    private String logoUrl;
    private String contactPhone;
    private String description;
}
