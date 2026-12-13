package com.airlinq.seatservice.service;

import com.airlinq.seatservice.client.AirlineClient;
import com.airlinq.seatservice.client.dto.AirlineResponse;
import com.airlinq.seatservice.exception.ResourceNotFoundException;
import com.airlinq.seatservice.util.CurrentUser;
import org.springframework.stereotype.Component;

@Component
public class AirlineOwnership {
    private final AirlineClient airlineClient;
    private final CurrentUser currentUser;

    public AirlineOwnership(AirlineClient airlineClient, CurrentUser currentUser) {
        this.airlineClient = airlineClient;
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
}
