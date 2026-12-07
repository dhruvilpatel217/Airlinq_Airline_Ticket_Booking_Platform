package com.airlinq.bookingservice.service;

import com.airlinq.bookingservice.enums.PassengerType;

import java.time.LocalDate;
import java.time.Period;
import java.util.List;

/**
 * Passenger type comes from age ON THE TRAVEL DATE (a 1-year-old booking for a flight after
 * their 2nd birthday is a child, not an infant), never from what the client claims.
 */
public final class PassengerRules {
    public static final int INFANT_UNDER = 2;
    public static final int CHILD_UNDER = 12;

    private PassengerRules() {
    }

    public static PassengerType classify(LocalDate dateOfBirth, LocalDate travelDate) {
        if (dateOfBirth == null || !dateOfBirth.isBefore(travelDate)) throw new IllegalArgumentException("INVALID_DATE_OF_BIRTH");
        int age = Period.between(dateOfBirth, travelDate).getYears();
        if (age < INFANT_UNDER) throw new IllegalArgumentException("INFANTS_NOT_SUPPORTED");
        return age < CHILD_UNDER ? PassengerType.CHILD : PassengerType.ADULT;
    }

    /** Children may not travel alone. */
    public static void requireAdult(List<PassengerType> types) {
        if (types.stream().noneMatch(type -> type == PassengerType.ADULT)) {
            throw new IllegalArgumentException("AT_LEAST_ONE_ADULT_REQUIRED");
        }
    }
}
