package com.airlinq.paymentservice.service;

import com.airlinq.paymentservice.dto.request.CreateOrderRequest;
import com.airlinq.paymentservice.dto.request.RefundRequest;
import com.airlinq.paymentservice.dto.request.VerifyPaymentRequest;
import com.airlinq.paymentservice.dto.response.OrderResponse;
import com.airlinq.paymentservice.dto.response.PageResponse;
import com.airlinq.paymentservice.dto.response.PaymentResponse;

public interface PaymentService {
    /** Idempotent per booking: an open (unpaid) order is reused instead of creating another. */
    OrderResponse createOrder(CreateOrderRequest request);

    /** Browser callback after checkout. Verifies the HMAC, captures, confirms the booking. */
    PaymentResponse verify(VerifyPaymentRequest request);

    PaymentResponse getByRef(String paymentRef);

    PageResponse<PaymentResponse> getMyPayments(int page, int size);

    /** Internal (booking-service): refund a captured payment. Idempotent. */
    PaymentResponse requestRefund(RefundRequest request);
}
