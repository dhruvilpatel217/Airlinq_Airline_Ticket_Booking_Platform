package com.airlinq.paymentservice;

import com.airlinq.paymentservice.gateway.HmacSigner;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class HmacSignerTest {

    @Test
    void matchesThePublishedHmacSha256TestVector() {
        // Well-known vector (also on Wikipedia's HMAC page).
        String mac = HmacSigner.hmacSha256Hex("key",
                "The quick brown fox jumps over the lazy dog".getBytes(StandardCharsets.UTF_8));
        assertEquals("f7bc83f430538424b13298e6aa6fb143ef4d59a14946175997479dbc2d1a3cd8", mac);
    }

    @Test
    void razorpayCheckoutSignatureIsOrderIdPipePaymentId() {
        byte[] message = "order_ABC|pay_XYZ".getBytes(StandardCharsets.UTF_8);
        String signature = HmacSigner.hmacSha256Hex("secret", message);

        assertTrue(HmacSigner.matches("secret", message, signature));
        assertTrue(HmacSigner.matches("secret", message, signature.toUpperCase()), "hex case must not matter");
        assertFalse(HmacSigner.matches("wrong-secret", message, signature));
        assertFalse(HmacSigner.matches("secret", "order_ABC|pay_OTHER".getBytes(StandardCharsets.UTF_8), signature));
        assertFalse(HmacSigner.matches("secret", message, null));
        assertFalse(HmacSigner.matches("", message, signature), "an unset secret must never validate");
    }
}
