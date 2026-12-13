package com.airlinq.pricingservice.enums;

public enum CabinClass {
    ECONOMY,
    PREMIUM_ECONOMY,
    BUSINESS,
    FIRST;

    public boolean isPremium() {
        return this != ECONOMY;
    }
}
