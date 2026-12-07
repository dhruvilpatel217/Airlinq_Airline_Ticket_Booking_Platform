package com.airlinq.bookingservice.controller;

import com.airlinq.bookingservice.dto.request.ConfirmBookingRequest;
import com.airlinq.bookingservice.dto.response.BookingResponse;
import com.airlinq.bookingservice.dto.response.PaymentViewResponse;
import com.airlinq.bookingservice.service.BookingConfirmationService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

/** payment-service only; not routed by the gateway. */
@RestController
@RequestMapping("/internal/bookings")
public class InternalBookingController {
    private final BookingConfirmationService confirmationService;

    public InternalBookingController(BookingConfirmationService confirmationService) {
        this.confirmationService = confirmationService;
    }

    @GetMapping("/{bookingRef}")
    public PaymentViewResponse get(@PathVariable String bookingRef) { return confirmationService.getForPayment(bookingRef); }

    @PostMapping("/{bookingRef}/confirm")
    public BookingResponse confirm(@PathVariable String bookingRef, @Valid @RequestBody ConfirmBookingRequest request) {
        return confirmationService.confirm(bookingRef, request);
    }
}
