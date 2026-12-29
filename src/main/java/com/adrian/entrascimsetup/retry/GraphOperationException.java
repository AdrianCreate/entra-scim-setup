package com.adrian.entrascimsetup.retry;

import com.adrian.entrascimsetup.graph.GraphApiException;
import java.time.Duration;
import java.util.List;

/** An operation that was given up, with the reason and everything that was tried. */
public class GraphOperationException extends RuntimeException {

    public enum StopReason {
        /** Retrying cannot fix this error, or it is not a call to a newly created object. */
        NOT_RETRYABLE,
        MAX_ATTEMPTS_REACHED,
        /** The next wait would have ended after {@link RetryPolicy#maxTotalWait()}. */
        TOTAL_WAIT_EXCEEDED,
        /** See {@link RetryPolicy#maxConsecutiveUnknown401()}. */
        REPEATED_UNKNOWN_401,
        /** The thread was told to stop, e.g. because the app is shutting down. */
        INTERRUPTED
    }

    private final String operationName;
    private final StopReason stopReason;
    private final List<RetryAttemptRecord> attempts;
    private final Duration totalElapsed;
    private final GraphApiException lastError;

    GraphOperationException(String operationName, StopReason stopReason, List<RetryAttemptRecord> attempts,
                            Duration totalElapsed, GraphApiException lastError) {
        super("'%s' failed after %d attempt(s) in %s (%s): %s".formatted(operationName, attempts.size(),
                totalElapsed, stopReason, lastError == null ? "not ready yet" : lastError.getMessage()), lastError);
        this.operationName = operationName;
        this.stopReason = stopReason;
        this.attempts = List.copyOf(attempts);
        this.totalElapsed = totalElapsed;
        this.lastError = lastError;
    }

    public String getOperationName() {
        return operationName;
    }

    public StopReason getStopReason() {
        return stopReason;
    }

    public List<RetryAttemptRecord> getAttempts() {
        return attempts;
    }

    public Duration getTotalElapsed() {
        return totalElapsed;
    }

    /** @return the error of the last attempt, or null if that call worked but the object was not ready */
    public GraphApiException getLastError() {
        return lastError;
    }
}
