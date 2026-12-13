package com.airlinq.bookingservice.client;

import com.airlinq.bookingservice.config.FeignConfig;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

@FeignClient(name = "payment-service", configuration = FeignConfig.class)
public interface PaymentClient {
    @PostMapping("/internal/payments/refunds")
    void requestRefund(@RequestBody RefundCommand command);

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    class RefundCommand {
        private String bookingRef;
        private String paymentRef;
    }
}
