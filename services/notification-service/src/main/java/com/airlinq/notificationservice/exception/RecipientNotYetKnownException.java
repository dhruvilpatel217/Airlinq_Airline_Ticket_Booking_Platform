package com.airlinq.notificationservice.exception;

public class RecipientNotYetKnownException extends RuntimeException {
    public RecipientNotYetKnownException(String message) {
        super(message);
    }
}
