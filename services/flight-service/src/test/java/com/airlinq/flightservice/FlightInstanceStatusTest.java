package com.airlinq.flightservice;

import com.airlinq.flightservice.enums.FlightInstanceStatus;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FlightInstanceStatusTest {
    @Test
    void followsTheDocumentedLifecycle() {
        assertTrue(FlightInstanceStatus.SCHEDULED.canTransitionTo(FlightInstanceStatus.BOARDING));
        assertTrue(FlightInstanceStatus.SCHEDULED.canTransitionTo(FlightInstanceStatus.DELAYED));
        assertTrue(FlightInstanceStatus.DELAYED.canTransitionTo(FlightInstanceStatus.BOARDING));
        assertTrue(FlightInstanceStatus.BOARDING.canTransitionTo(FlightInstanceStatus.DEPARTED));
        assertTrue(FlightInstanceStatus.DEPARTED.canTransitionTo(FlightInstanceStatus.ARRIVED));
        assertFalse(FlightInstanceStatus.ARRIVED.canTransitionTo(FlightInstanceStatus.BOARDING));
        assertFalse(FlightInstanceStatus.CANCELLED.canTransitionTo(FlightInstanceStatus.DEPARTED));
    }
}
