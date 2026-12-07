package com.airlinq.paymentservice.client;

import com.airlinq.paymentservice.client.dto.BookingView;
import com.airlinq.paymentservice.client.dto.ConfirmBookingCommand;
import com.airlinq.paymentservice.config.FeignConfig;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

/** booking-service internal API (reached through Eureka, never through the gateway). */
@FeignClient(name = "booking-service", configuration = FeignConfig.class)
public interface BookingClient {
    @GetMapping("/internal/bookings/{bookingRef}")
    BookingView getBooking(@PathVariable("bookingRef") String bookingRef);

    @PostMapping("/internal/bookings/{bookingRef}/confirm")
    void confirm(@PathVariable("bookingRef") String bookingRef, @RequestBody ConfirmBookingCommand command);
}
