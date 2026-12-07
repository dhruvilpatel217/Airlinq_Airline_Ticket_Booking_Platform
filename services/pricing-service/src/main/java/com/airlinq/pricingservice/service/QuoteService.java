package com.airlinq.pricingservice.service;

import com.airlinq.pricingservice.dto.request.CreateQuoteRequest;
import com.airlinq.pricingservice.dto.response.QuoteResponse;

public interface QuoteService {
    QuoteResponse create(CreateQuoteRequest request);

    QuoteResponse getByQuoteId(String quoteId);
}
