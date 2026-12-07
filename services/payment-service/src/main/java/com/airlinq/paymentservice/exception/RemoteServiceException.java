package com.airlinq.paymentservice.exception;

import lombok.Getter;

@Getter
public class RemoteServiceException extends RuntimeException {
    private final String service;

    public RemoteServiceException(String message, String service) {
        super(message);
        this.service = service;
    }
}
