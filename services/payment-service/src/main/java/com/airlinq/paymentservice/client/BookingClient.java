package com.airlinq.paymentservice.client;

import com.airlinq.paymentservice.client.dto.BookingView;
import com.airlinq.paymentservice.config.FeignConfig;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@FeignClient(name = "booking-service", configuration = FeignConfig.class)
public interface BookingClient {
    @GetMapping("/internal/bookings/{bookingRef}")
    BookingView getBooking(@PathVariable("bookingRef") String bookingRef);
}
