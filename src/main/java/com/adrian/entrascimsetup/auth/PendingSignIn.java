package com.adrian.entrascimsetup.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * The two one-time random values we remember between sending the admin to Microsoft and their return.
 *
 * @param state        comes back with the admin; proves this browser started the sign-in
 * @param codeVerifier PKCE secret. Microsoft first gets only its hash, then the value itself, which
 *                     proves that whoever redeems the code also started the sign-in.
 */
record PendingSignIn(String state, String codeVerifier) {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder BASE64_URL = Base64.getUrlEncoder().withoutPadding();

    static PendingSignIn create() {
        return new PendingSignIn(randomValue(), randomValue());
    }

    /** The PKCE "S256" hash of the verifier. */
    String codeChallenge() {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(codeVerifier.getBytes(StandardCharsets.US_ASCII));
            return BASE64_URL.encodeToString(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every Java version must support SHA-256", e);
        }
    }

    boolean hasState(String received) {
        return received != null && MessageDigest.isEqual(
                state.getBytes(StandardCharsets.UTF_8), received.getBytes(StandardCharsets.UTF_8));
    }

    private static String randomValue() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return BASE64_URL.encodeToString(bytes);
    }

    @Override
    public String toString() {
        return "PendingSignIn[****]";
    }
}
