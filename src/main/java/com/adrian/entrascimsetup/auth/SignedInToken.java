package com.adrian.entrascimsetup.auth;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** The admin's Graph access token. Kept only in the server-side session. */
public record SignedInToken(String accessToken, Instant expiresAt, List<String> scopes) {

    /** Stop using a token slightly early, so it does not expire while a request is on its way. */
    private static final Duration SAFETY_MARGIN = Duration.ofMinutes(1);

    boolean isUsableAt(Instant now) {
        return now.isBefore(expiresAt.minus(SAFETY_MARGIN));
    }

    /** Replaces the generated record toString, which would include the token. */
    @Override
    public String toString() {
        return "SignedInToken[accessToken=****, expiresAt=" + expiresAt + ", scopes=" + scopes + "]";
    }
}
