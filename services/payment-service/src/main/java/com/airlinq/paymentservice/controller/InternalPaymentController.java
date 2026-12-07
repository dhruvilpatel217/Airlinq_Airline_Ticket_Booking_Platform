package com.airlinq.paymentservice.controller;

import com.airlinq.paymentservice.dto.request.RefundRequest;
import com.airlinq.paymentservice.dto.response.PaymentResponse;
import com.airlinq.paymentservice.service.PaymentService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/** booking-service only (cancellation refunds); not routed by the gateway. */
@RestController
@RequestMapping("/internal/payments")
public class InternalPaymentController {
    private final PaymentService paymentService;

    public InternalPaymentController(PaymentService paymentService) { this.paymentService = paymentService; }

    @PostMapping("/refunds")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public PaymentResponse requestRefund(@Valid @RequestBody RefundRequest request) { return paymentService.requestRefund(request); }
}
