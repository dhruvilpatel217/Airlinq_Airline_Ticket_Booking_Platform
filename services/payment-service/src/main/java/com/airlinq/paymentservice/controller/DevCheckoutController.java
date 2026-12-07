package com.airlinq.paymentservice.controller;

import com.airlinq.paymentservice.exception.ResourceNotFoundException;
import com.airlinq.paymentservice.gateway.FakeGateway;
import com.airlinq.paymentservice.repository.PaymentRepository;
import com.airlinq.paymentservice.util.CurrentUser;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Exists ONLY with payment.gateway=fake. Plays the role of Razorpay's browser checkout so the
 * full flow can be tested from Postman: create order -> this endpoint -> POST /api/payments/verify.
 */
@RestController
@ConditionalOnProperty(prefix = "payment", name = "gateway", havingValue = "fake", matchIfMissing = true)
public class DevCheckoutController {
    private final FakeGateway fakeGateway;
    private final PaymentRepository payments;
    private final CurrentUser currentUser;

    public DevCheckoutController(FakeGateway fakeGateway, PaymentRepository payments, CurrentUser currentUser) {
        this.fakeGateway = fakeGateway;
        this.payments = payments;
        this.currentUser = currentUser;
    }

    @PostMapping("/api/payments/dev/checkout/{gatewayOrderId}")
    public FakeGateway.CheckoutResult checkout(@PathVariable String gatewayOrderId) {
        Long userId = currentUser.requireId();
        payments.findByGatewayOrderId(gatewayOrderId).filter(payment -> payment.getUserId().equals(userId))
                .orElseThrow(() -> new ResourceNotFoundException("PAYMENT_NOT_FOUND"));
        return fakeGateway.simulateCheckout(gatewayOrderId);
    }
}
