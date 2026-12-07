package com.airlinq.pricingservice.enums;

/** Mirrors airline-service CabinClass; the aircraft capacities decide which ones are sellable. */
public enum CabinClass {
    ECONOMY,
    PREMIUM_ECONOMY,
    BUSINESS,
    FIRST;

    public boolean isPremium() {
        return this != ECONOMY;
    }
}
