package com.airlinq.paymentservice.controller;

import com.airlinq.paymentservice.service.WebhookService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class WebhookController {
    private final WebhookService webhookService;

    public WebhookController(WebhookService webhookService) { this.webhookService = webhookService; }

    // raw bytes on purpose: the HMAC is over the exact body Razorpay sent
    @PostMapping("/api/payments/webhook")
    public ResponseEntity<Void> receive(@RequestBody byte[] rawBody,
                                        @RequestHeader(value = "X-Razorpay-Signature", required = false) String signature,
                                        @RequestHeader(value = "X-Razorpay-Event-Id", required = false) String eventId) {
        boolean processed = webhookService.handle(rawBody, signature, eventId);
        return processed ? ResponseEntity.ok().build() : ResponseEntity.ok().header("X-Duplicate-Event", "true").build();
    }
}
