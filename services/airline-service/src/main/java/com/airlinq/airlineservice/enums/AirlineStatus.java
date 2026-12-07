package com.airlinq.airlineservice.enums;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

public enum AirlineStatus {

    PENDING,
    APPROVED,
    SUSPENDED,
    BANNED;

    private static final Map<AirlineStatus, Set<AirlineStatus>> ALLOWED = Map.of(
            PENDING, EnumSet.of(APPROVED, BANNED),
            APPROVED, EnumSet.of(SUSPENDED, BANNED),
            SUSPENDED, EnumSet.of(APPROVED, BANNED),
            BANNED, EnumSet.noneOf(AirlineStatus.class)
    );

    public boolean canTransitionTo(AirlineStatus target) {
        return ALLOWED.get(this).contains(target);
    }
}
