package com.airlinq.airlineservice;

import com.airlinq.airlineservice.controller.AirlineController;
import com.airlinq.airlineservice.dto.request.StatusUpdateRequest;
import com.airlinq.airlineservice.dto.response.AirlineResponse;
import com.airlinq.airlineservice.enums.AirlineStatus;
import com.airlinq.airlineservice.service.AirlineService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;

@ExtendWith(MockitoExtension.class)
class AirlineControllerContractTest {

    @Mock
    private AirlineService airlineService;

    @InjectMocks
    private AirlineController airlineController;

    @Test
    void approveEndpointAcceptsReasonObjectAndReturnsAirlineResponse() {
        AirlineResponse response = AirlineResponse.builder()
                .id(10L)
                .code("6E")
                .name("IndiGo")
                .status(AirlineStatus.APPROVED)
                .build();

        given(airlineService.approve(eq(10L), any(StatusUpdateRequest.class))).willReturn(response);

        StatusUpdateRequest request = new StatusUpdateRequest("Documents verified");
        AirlineResponse result = airlineController.approve(10L, request);

        assertEquals(10L, result.getId());
        assertEquals(AirlineStatus.APPROVED, result.getStatus());
    }
}
