package com.airlinq.paymentservice.gateway;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;

public final class HmacSigner {
    private HmacSigner() {
    }

    public static String hmacSha256Hex(String secret, byte[] message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(message));
        } catch (GeneralSecurityException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public static boolean matches(String secret, byte[] message, String providedHex) {
        if (secret == null || secret.isBlank() || providedHex == null || providedHex.isBlank()) return false;
        byte[] expected = hmacSha256Hex(secret, message).getBytes(StandardCharsets.US_ASCII);
        byte[] provided = providedHex.trim().toLowerCase().getBytes(StandardCharsets.US_ASCII);
        // constant-time compare on purpose, String.equals leaks timing
        return MessageDigest.isEqual(expected, provided);
    }
}
