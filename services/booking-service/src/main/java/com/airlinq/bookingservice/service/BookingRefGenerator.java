package com.airlinq.bookingservice.service;

import org.springframework.stereotype.Component;

import java.security.SecureRandom;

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
