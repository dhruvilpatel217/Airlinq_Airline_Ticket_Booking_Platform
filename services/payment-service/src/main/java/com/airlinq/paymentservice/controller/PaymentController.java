package com.airlinq.paymentservice.controller;

import com.airlinq.paymentservice.dto.request.CreateOrderRequest;
import com.airlinq.paymentservice.dto.request.VerifyPaymentRequest;
import com.airlinq.paymentservice.dto.response.OrderResponse;
import com.airlinq.paymentservice.dto.response.PageResponse;
import com.airlinq.paymentservice.dto.response.PaymentResponse;
import com.airlinq.paymentservice.service.PaymentService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/payments")
public class PaymentController {
    private final PaymentService paymentService;

    public PaymentController(PaymentService paymentService) { this.paymentService = paymentService; }

    @PostMapping("/orders")
    @ResponseStatus(HttpStatus.CREATED)
    public OrderResponse createOrder(@Valid @RequestBody CreateOrderRequest request) { return paymentService.createOrder(request); }

    @PostMapping("/verify")
    public PaymentResponse verify(@Valid @RequestBody VerifyPaymentRequest request) { return paymentService.verify(request); }

    @GetMapping("/my")
    public PageResponse<PaymentResponse> myPayments(@RequestParam(defaultValue = "0") int page,
                                                    @RequestParam(defaultValue = "10") int size) {
        return paymentService.getMyPayments(page, size);
    }

    @GetMapping("/{paymentRef}")
    public PaymentResponse get(@PathVariable String paymentRef) { return paymentService.getByRef(paymentRef); }
}
