package com.airlinq.pricingservice.controller;

import com.airlinq.pricingservice.dto.request.CreateQuoteRequest;
import com.airlinq.pricingservice.dto.response.QuoteResponse;
import com.airlinq.pricingservice.service.QuoteService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/pricing/quotes")
public class QuoteController {
    private final QuoteService quoteService;

    public QuoteController(QuoteService quoteService) { this.quoteService = quoteService; }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public QuoteResponse create(@Valid @RequestBody CreateQuoteRequest request) { return quoteService.create(request); }

    @GetMapping("/{quoteId}")
    public QuoteResponse get(@PathVariable String quoteId) { return quoteService.getByQuoteId(quoteId); }
}
