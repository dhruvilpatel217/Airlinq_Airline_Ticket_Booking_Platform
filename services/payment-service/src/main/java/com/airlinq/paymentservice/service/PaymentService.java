package com.airlinq.paymentservice.service;

import com.airlinq.paymentservice.dto.request.CreateOrderRequest;
import com.airlinq.paymentservice.dto.request.RefundRequest;
import com.airlinq.paymentservice.dto.request.VerifyPaymentRequest;
import com.airlinq.paymentservice.dto.response.OrderResponse;
import com.airlinq.paymentservice.dto.response.PageResponse;
import com.airlinq.paymentservice.dto.response.PaymentResponse;

public interface PaymentService {
    OrderResponse createOrder(CreateOrderRequest request);

    PaymentResponse verify(VerifyPaymentRequest request);

    PaymentResponse getByRef(String paymentRef);

    PageResponse<PaymentResponse> getMyPayments(int page, int size);

    PaymentResponse requestRefund(RefundRequest request);
}
