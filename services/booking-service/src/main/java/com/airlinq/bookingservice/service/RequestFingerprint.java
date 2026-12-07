package com.airlinq.bookingservice.service;

import com.airlinq.bookingservice.dto.request.CreateBookingRequest;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/**
 * SHA-256 of the normalised request. Stored with the idempotency key so a retry with the same
 * key but a different body (a client bug) is rejected instead of silently returning a booking
 * for something else.
 */
public final class RequestFingerprint {
    private RequestFingerprint() {
    }

    public static String of(CreateBookingRequest request) {
        StringBuilder canonical = new StringBuilder()
                .append(request.getQuoteId().trim()).append('\n')
                .append(request.getContactEmail().trim().toLowerCase(Locale.ROOT)).append('\n')
                .append(request.getContactPhone().trim()).append('\n');
        for (CreateBookingRequest.Passenger p : request.getPassengers()) {
            canonical.append(p.getFirstName().trim().toLowerCase(Locale.ROOT)).append('|')
                    .append(p.getLastName().trim().toLowerCase(Locale.ROOT)).append('|')
                    .append(p.getDateOfBirth()).append('|')
                    .append(p.getGender()).append('|')
                    .append(p.getSeatInstanceId()).append('\n');
        }
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
