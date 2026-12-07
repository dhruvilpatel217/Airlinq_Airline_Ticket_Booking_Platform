package com.airlinq.bookingservice.client;

import com.airlinq.bookingservice.client.dto.QuoteResponse;
import com.airlinq.bookingservice.config.FeignConfig;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@FeignClient(name = "pricing-service", configuration = FeignConfig.class)
public interface PricingClient {
    /** Caller headers are forwarded, so pricing-service returns 404 for someone else's quote. */
    @GetMapping("/api/pricing/quotes/{quoteId}")
    QuoteResponse getQuote(@PathVariable("quoteId") String quoteId);
}
