package com.adrian.entrascimsetup.retry;

import com.adrian.entrascimsetup.graph.GraphErrorCategory;
import java.time.Duration;

/**
 * What happened in one unsuccessful attempt.
 *
 * @param attempt       1 for the first call
 * @param elapsed       time from the start of the operation to the end of this attempt
 * @param errorCategory null if the call worked but the object was not ready yet
 * @param httpStatus    null if not ready yet, or if no response arrived
 * @param nextDelay     planned wait before the next attempt; null if this was the last one
 */
public record RetryAttemptRecord(
        int attempt,
        Duration elapsed,
        GraphErrorCategory errorCategory,
        Integer httpStatus,
        Duration nextDelay) {

    /** Short text for logs and the UI, e.g. "TRANSIENT_INFRA (HTTP 503)" or "not ready yet". */
    public String outcome() {
        if (errorCategory == null) {
            return "not ready yet";
        }
        return errorCategory + (httpStatus == null ? " (no response)" : " (HTTP " + httpStatus + ")");
    }
}
