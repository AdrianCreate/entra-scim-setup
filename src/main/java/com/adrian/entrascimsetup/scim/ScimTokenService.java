package com.adrian.entrascimsetup.scim;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import org.springframework.stereotype.Service;

/**
 * The secret that Entra must send with every SCIM request. We keep only its SHA-256 hash, in memory:
 * enough to recognise the token, but not to reveal it. After a restart, a new token is needed.
 */
@Service
public class ScimTokenService {

    private static final int TOKEN_BYTES = 32;

    private final SecureRandom random = new SecureRandom();
    private final Clock clock;
    private volatile ActiveToken active;

    ScimTokenService(Clock clock) {
        this.clock = clock;
    }

    private record ActiveToken(byte[] digest, Instant createdAt, String fingerprint) {
    }

    /** The only place where the token itself is ever available. */
    public record GeneratedToken(String token, Instant createdAt, String fingerprint) {

        /** Replaces the generated record toString, which would include the token. */
        @Override
        public String toString() {
            return "GeneratedToken[token=****, createdAt=" + createdAt + ", fingerprint=" + fingerprint + "]";
        }
    }

    /** @param fingerprint start of the token's hash: tells two tokens apart without revealing either */
    public record TokenMetadata(boolean configured, Instant createdAt, String fingerprint) {
    }

    /** Creates a new token. The previous one stops working immediately. */
    public GeneratedToken generateAndActivate() {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        byte[] digest = sha256(token);
        ActiveToken created = new ActiveToken(digest, clock.instant(), HexFormat.of().formatHex(digest, 0, 4));
        active = created;
        return new GeneratedToken(token, created.createdAt(), created.fingerprint());
    }

    public boolean isValid(String bearerToken) {
        ActiveToken current = active;
        if (current == null || bearerToken == null || bearerToken.isBlank()) {
            return false;
        }
        // Takes equally long wherever the difference is, so response times do not help with guessing.
        return MessageDigest.isEqual(current.digest(), sha256(bearerToken));
    }

    public boolean hasActiveToken() {
        return active != null;
    }

    public TokenMetadata getTokenMetadata() {
        ActiveToken current = active;
        return current == null
                ? new TokenMetadata(false, null, null)
                : new TokenMetadata(true, current.createdAt(), current.fingerprint());
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every Java platform must support SHA-256", e);
        }
    }
}
