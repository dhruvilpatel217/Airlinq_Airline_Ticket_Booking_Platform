package com.airlinq.pricingservice.service;

import com.airlinq.pricingservice.client.AirlineClient;
import com.airlinq.pricingservice.client.dto.AirlineResponse;
import com.airlinq.pricingservice.entity.Fare;
import com.airlinq.pricingservice.exception.ResourceNotFoundException;
import com.airlinq.pricingservice.repository.FareRepository;
import com.airlinq.pricingservice.util.CurrentUser;
import org.springframework.stereotype.Component;

/**
 * The one place that answers "which airline does the caller own, and may they touch this fare?".
 * The airline id always comes from the token (via airline-service), never from the request body,
 * which is what prevents one owner editing another owner's fares (IDOR).
 */
@Component
public class AirlineOwnership {
    private final AirlineClient airlineClient;
    private final FareRepository fareRepository;
    private final CurrentUser currentUser;

    public AirlineOwnership(AirlineClient airlineClient, FareRepository fareRepository, CurrentUser currentUser) {
        this.airlineClient = airlineClient;
        this.fareRepository = fareRepository;
        this.currentUser = currentUser;
    }

    public AirlineResponse ownerAirline() {
        currentUser.requireId();
        AirlineResponse airline = airlineClient.getOwnAirline();
        if (airline == null || airline.getId() == null) throw new ResourceNotFoundException("AIRLINE_NOT_FOUND");
        return airline;
    }

    public AirlineResponse approvedOwnerAirline() {
        AirlineResponse airline = ownerAirline();
        if (!"APPROVED".equalsIgnoreCase(airline.getStatus())) throw new IllegalStateException("AIRLINE_NOT_APPROVED");
        return airline;
    }

    /** 404 (not 403) for someone else's fare, so fare ids of other airlines are not confirmed to exist. */
    public Fare ownedFare(Long fareId, Long airlineId) {
        return fareRepository.findByIdAndAirlineId(fareId, airlineId)
                .orElseThrow(() -> new ResourceNotFoundException("FARE_NOT_FOUND"));
    }
}
