package com.adrian.entrascimsetup.retry;

import com.adrian.entrascimsetup.graph.GraphApiException;
import com.adrian.entrascimsetup.graph.GraphErrorCategory;
import com.adrian.entrascimsetup.retry.GraphOperationException.StopReason;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Repeats Graph calls while waiting can help, within the limits of a {@link RetryPolicy}.
 * When it gives up, it throws a {@link GraphOperationException}. Other exceptions pass through.
 *
 * <p><b>Actions must be safe to repeat.</b> A create that timed out may still have worked, so an
 * action that creates something must look for the existing object first, every time it runs.
 */
@Component
public class GraphRetryExecutor {

    private static final Logger log = LoggerFactory.getLogger(GraphRetryExecutor.class);

    private final Sleeper sleeper;
    private final Clock clock;
    private final DoubleSupplier jitterSource;

    public GraphRetryExecutor(Sleeper sleeper, Clock clock, DoubleSupplier jitterSource) {
        this.sleeper = sleeper;
        this.clock = clock;
        this.jitterSource = jitterSource;
    }

    /** For ordinary calls. A 404 or unexplained 401 is taken at face value and not retried. */
    public <T> T execute(String operationName, RetryPolicy policy, Supplier<T> action) {
        return run(operationName, policy, action, result -> true, false);
    }

    /** For calls to an object we have just created, which may not be visible everywhere yet. */
    public <T> T executeAfterCreate(String operationName, RetryPolicy policy, Supplier<T> action) {
        return run(operationName, policy, action, result -> true, true);
    }

    /**
     * Repeats the probe until it returns an object that is ready. As after a create, a 404 counts
     * as "not there yet". A null result counts as not ready.
     */
    public <T> T waitUntilReady(String operationName, RetryPolicy policy, Supplier<T> probe, Predicate<T> isReady) {
        return run(operationName, policy, probe, result -> result != null && isReady.test(result), true);
    }

    private <T> T run(String operationName, RetryPolicy policy, Supplier<T> action, Predicate<T> isDone,
                      boolean allowPropagationLag) {
        Instant start = clock.instant();
        List<RetryAttemptRecord> attempts = new ArrayList<>();
        int unknown401sInARow = 0;

        for (int attempt = 1; ; attempt++) {
            GraphApiException error = null;
            try {
                T result = action.get();
                if (isDone.test(result)) {
                    if (attempt > 1) {
                        log.info("'{}' succeeded on attempt {} after {}", operationName, attempt, since(start));
                    }
                    return result;
                }
            } catch (GraphApiException e) {
                error = e;
            }

            Duration elapsed = since(start);
            Duration delay = nextDelay(policy, attempt, error);
            unknown401sInARow = isUnknown401(error) ? unknown401sInARow + 1 : 0;

            StopReason stop = null;
            if (error != null && !error.isRetryable(allowPropagationLag)) {
                stop = StopReason.NOT_RETRYABLE;
            } else if (unknown401sInARow >= policy.maxConsecutiveUnknown401()) {
                stop = StopReason.REPEATED_UNKNOWN_401;
            } else if (attempt >= policy.maxAttempts()) {
                stop = StopReason.MAX_ATTEMPTS_REACHED;
            } else if (delay.compareTo(policy.maxTotalWait().minus(elapsed)) > 0) {
                stop = StopReason.TOTAL_WAIT_EXCEEDED;
            }

            attempts.add(new RetryAttemptRecord(attempt, elapsed,
                    error == null ? null : error.getCategory(),
                    error == null ? null : error.getContext().httpStatus(),
                    stop == null ? delay : null));

            if (stop == null) {
                logRetry(operationName, attempts.getLast(), error);
                if (sleep(delay)) {
                    continue;
                }
                stop = StopReason.INTERRUPTED;
            }
            GraphOperationException failure =
                    new GraphOperationException(operationName, stop, attempts, since(start), error);
            log.warn("Giving up: {}", failure.getMessage());
            throw failure;
        }
    }

    private Duration since(Instant start) {
        return Duration.between(start, clock.instant());
    }

    private Duration nextDelay(RetryPolicy policy, int attempt, GraphApiException error) {
        Long retryAfter = error == null ? null : error.getContext().retryAfterSeconds();
        if (retryAfter != null && retryAfter > 0) { // 0 would mean calling again with no pause at all
            return Duration.ofSeconds(retryAfter);
        }
        double maxMillis = policy.maxDelay().toMillis();
        double backoff = Math.min(maxMillis, policy.initialDelay().toMillis() * Math.pow(2, attempt - 1));
        double jitter = 1 + policy.jitterRatio() * (2 * jitterSource.getAsDouble() - 1);
        return Duration.ofMillis(Math.round(Math.min(maxMillis, backoff * jitter)));
    }

    private static boolean isUnknown401(GraphApiException error) {
        return error != null
                && error.getCategory() == GraphErrorCategory.TRANSIENT_PROPAGATION
                && Integer.valueOf(401).equals(error.getContext().httpStatus());
    }

    /** @return false if interrupted */
    private boolean sleep(Duration delay) {
        try {
            sleeper.sleep(delay);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // tell the calling code too
            return false;
        }
    }

    private static void logRetry(String operationName, RetryAttemptRecord attempt, GraphApiException error) {
        if (error == null) {
            log.debug("'{}' attempt {}: not ready yet, next attempt in {}",
                    operationName, attempt.attempt(), attempt.nextDelay());
        } else {
            log.warn("'{}' attempt {}: {}, code={}, request-id={}, next attempt in {}",
                    operationName, attempt.attempt(), attempt.outcome(), error.getContext().errorCode(),
                    error.getContext().requestId(), attempt.nextDelay());
        }
    }
}
