package com.airlinq.bookingservice.client;

import com.airlinq.bookingservice.config.FeignConfig;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

/** payment-service internal API (Eureka, not the gateway). */
@FeignClient(name = "payment-service", configuration = FeignConfig.class)
public interface PaymentClient {
    /** Idempotent in payment-service: at most one refund per payment. */
    @PostMapping("/internal/payments/refunds")
    void requestRefund(@RequestBody RefundCommand command);

    record RefundCommand(String bookingRef, String paymentRef) {
    }
}
