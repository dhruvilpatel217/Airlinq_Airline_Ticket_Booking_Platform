package com.airlinq.seatservice.dto.response;

import com.airlinq.seatservice.enums.CabinClass;

import java.util.List;

public record AvailabilityResponse(Long flightInstanceId, List<CabinAvailability> cabins) {

    /**
     * @param loadFactor (booked + held) / (total - blocked); what pricing-service uses for demand pricing
     */
    public record CabinAvailability(CabinClass cabinClass, long total, long available, long held,
                                    long booked, long blocked, double loadFactor) {
    }
}
