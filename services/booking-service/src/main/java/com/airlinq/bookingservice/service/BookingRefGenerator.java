package com.airlinq.bookingservice.service;

import org.springframework.stereotype.Component;

import java.security.SecureRandom;

/**
 * PNR-style reference: "AQ" + 6 characters from an alphabet without look-alikes (no 0/O, 1/I/L).
 * 30^6 = 729M combinations, so collisions are rare; the unique key catches the rest and the
 * caller retries with a new reference.
 */
@Component
public class BookingRefGenerator {
    private static final char[] ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ2345679".toCharArray();
    private final SecureRandom random = new SecureRandom();

    public String next() {
        StringBuilder ref = new StringBuilder("AQ");
        for (int i = 0; i < 6; i++) ref.append(ALPHABET[random.nextInt(ALPHABET.length)]);
        return ref.toString();
    }
}
