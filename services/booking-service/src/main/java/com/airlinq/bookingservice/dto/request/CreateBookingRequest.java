package com.airlinq.bookingservice.dto.request;

import com.airlinq.bookingservice.enums.Gender;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Past;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDate;
import java.util.List;

/**
 * Price, flight and cabin are NOT in the body: they come from the pricing quote, which the
 * server reads itself. A client can't book at a price it invented.
 */
@Data
public class CreateBookingRequest {
    @NotBlank
    @Size(max = 36)
    private String quoteId;

    @NotEmpty
    @Size(max = 9)
    @Valid
    private List<Passenger> passengers;

    @NotBlank
    @Email
    @Size(max = 120)
    private String contactEmail;

    @NotBlank
    @Pattern(regexp = "^\\+?[0-9]{8,15}$")
    private String contactPhone;

    @Data
    public static class Passenger {
        @NotBlank
        @Size(max = 50)
        private String firstName;
        @NotBlank
        @Size(max = 50)
        private String lastName;
        @NotNull
        @Past
        private LocalDate dateOfBirth;
        @NotNull
        private Gender gender;
        /** The seat chosen on the seat map for this passenger. */
        @NotNull
        private Long seatInstanceId;
    }
}
