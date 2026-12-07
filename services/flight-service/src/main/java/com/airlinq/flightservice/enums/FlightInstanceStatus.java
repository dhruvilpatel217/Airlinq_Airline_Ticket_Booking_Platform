package com.airlinq.flightservice.enums;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

public enum FlightInstanceStatus {
    SCHEDULED,
    BOARDING,
    DEPARTED,
    ARRIVED,
    CANCELLED,
    DELAYED;

    private static final Map<FlightInstanceStatus, Set<FlightInstanceStatus>> ALLOWED = Map.of(
            SCHEDULED, EnumSet.of(BOARDING, DELAYED, CANCELLED),
            DELAYED, EnumSet.of(BOARDING, CANCELLED),
            BOARDING, EnumSet.of(DEPARTED, CANCELLED),
            DEPARTED, EnumSet.of(ARRIVED),
            ARRIVED, EnumSet.noneOf(FlightInstanceStatus.class),
            CANCELLED, EnumSet.noneOf(FlightInstanceStatus.class)
    );

    public boolean canTransitionTo(FlightInstanceStatus target) {
        return ALLOWED.get(this).contains(target);
    }
}
