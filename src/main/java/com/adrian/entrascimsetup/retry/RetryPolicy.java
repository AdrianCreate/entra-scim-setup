package com.adrian.entrascimsetup.retry;

import java.time.Duration;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Limits for retrying one operation. Whichever limit is reached first stops it.
 *
 * @param initialDelay             wait after the first failure; doubles after each further one
 * @param maxDelay                 upper limit for a calculated wait (not for a wait Graph asks for)
 * @param maxTotalWait             no wait may end later than this after the start. A request that is
 *                                 already running is not cut off; the HTTP timeouts limit that.
 * @param maxAttempts              total number of calls, including the first
 * @param maxConsecutiveUnknown401 stop after this many unexplained 401s in a row, because they may
 *                                 mean a real sign-in problem and not just a new object
 * @param jitterRatio              random variation of each wait: 0.2 means up to 20% shorter or longer
 */
public record RetryPolicy(
        @DefaultValue("500ms") Duration initialDelay,
        @DefaultValue("5s") Duration maxDelay,
        @DefaultValue("30s") Duration maxTotalWait,
        @DefaultValue("6") int maxAttempts,
        @DefaultValue("3") int maxConsecutiveUnknown401,
        @DefaultValue("0.2") double jitterRatio) {

    public RetryPolicy {
        require(initialDelay.isPositive(), "initialDelay must be positive");
        require(maxDelay.compareTo(initialDelay) >= 0, "maxDelay must not be shorter than initialDelay");
        require(maxTotalWait.isPositive(), "maxTotalWait must be positive");
        require(maxAttempts >= 1, "maxAttempts must be at least 1");
        require(maxConsecutiveUnknown401 >= 1, "maxConsecutiveUnknown401 must be at least 1");
        require(jitterRatio >= 0 && jitterRatio < 1, "jitterRatio must be at least 0 and below 1");
    }

    private static void require(boolean valid, String message) {
        if (!valid) {
            throw new IllegalArgumentException("Retry policy: " + message);
        }
    }
}
