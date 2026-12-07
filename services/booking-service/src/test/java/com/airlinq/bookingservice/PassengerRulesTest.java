package com.airlinq.bookingservice;

import com.airlinq.bookingservice.enums.PassengerType;
import com.airlinq.bookingservice.service.PassengerRules;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PassengerRulesTest {
    private static final LocalDate TRAVEL = LocalDate.of(2027, 1, 15);

    @Test
    void typeIsDerivedFromAgeOnTheTravelDate() {
        assertEquals(PassengerType.ADULT, PassengerRules.classify(LocalDate.of(1990, 6, 1), TRAVEL));
        assertEquals(PassengerType.CHILD, PassengerRules.classify(LocalDate.of(2018, 6, 1), TRAVEL));
        // Turns 12 on the travel date -> adult on that flight.
        assertEquals(PassengerType.ADULT, PassengerRules.classify(LocalDate.of(2015, 1, 15), TRAVEL));
        // Turns 12 the day after -> still a child.
        assertEquals(PassengerType.CHILD, PassengerRules.classify(LocalDate.of(2015, 1, 16), TRAVEL));
    }

    @Test
    void infantsAndImpossibleBirthDatesAreRejected() {
        assertEquals("INFANTS_NOT_SUPPORTED",
                assertThrows(IllegalArgumentException.class, () -> PassengerRules.classify(LocalDate.of(2025, 6, 1), TRAVEL)).getMessage());
        assertEquals("INVALID_DATE_OF_BIRTH",
                assertThrows(IllegalArgumentException.class, () -> PassengerRules.classify(TRAVEL, TRAVEL)).getMessage());
    }

    @Test
    void childrenCannotTravelAlone() {
        assertThrows(IllegalArgumentException.class, () -> PassengerRules.requireAdult(List.of(PassengerType.CHILD)));
        assertDoesNotThrow(() -> PassengerRules.requireAdult(List.of(PassengerType.CHILD, PassengerType.ADULT)));
    }
}
