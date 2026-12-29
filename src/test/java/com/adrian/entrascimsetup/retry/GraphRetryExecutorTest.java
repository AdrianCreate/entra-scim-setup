package com.adrian.entrascimsetup.retry;

import static com.adrian.entrascimsetup.graph.GraphErrorCategory.TRANSIENT_INFRA;
import static com.adrian.entrascimsetup.graph.GraphErrorCategory.TRANSIENT_PROPAGATION;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.adrian.entrascimsetup.graph.GraphApiException;
import com.adrian.entrascimsetup.graph.GraphErrorClassifier;
import com.adrian.entrascimsetup.retry.GraphOperationException.StopReason;
import java.net.SocketTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import tools.jackson.databind.json.JsonMapper;

/** Time is simulated: sleeping only moves the fake clock forward, so nothing here really waits. */
class GraphRetryExecutorTest {

    /** 500ms, 1s, 2s, 4s, 5s, 5s... with room for many attempts. */
    private static final RetryPolicy POLICY = new RetryPolicy(
            Duration.ofMillis(500), Duration.ofSeconds(5), Duration.ofSeconds(30), 100, 3, 0.2);

    private final FakeClock clock = new FakeClock();
    private final List<Duration> sleeps = new ArrayList<>();
    private final GraphErrorClassifier classifier = new GraphErrorClassifier(new JsonMapper(), clock);
    private double random = 0.5; // the middle: no jitter
    private final GraphRetryExecutor executor = new GraphRetryExecutor(this::fakeSleep, clock, () -> random);

    record Item(boolean ready) {
    }

    @ParameterizedTest
    @CsvSource({"404, Request_ResourceNotFound", "401, UnknownError"})
    void retriesPropagationErrorsAfterCreateUntilTheObjectAppears(int status, String code) {
        Script<String> calls = new Script<>(error(status, code), error(status, code), "found");

        assertThat(executor.executeAfterCreate("read app", POLICY, calls)).isEqualTo("found");

        assertThat(calls.count).isEqualTo(3);
        assertThat(sleeps).containsExactly(Duration.ofMillis(500), Duration.ofSeconds(1));
    }

    @Test
    void persistentUnknown401StopsAtItsOwnLimit() {
        Script<String> calls = Script.always(error(401, "UnknownError"));

        GraphOperationException e = failureOf(() -> executor.executeAfterCreate("read app", POLICY, calls));

        assertThat(e.getStopReason()).isEqualTo(StopReason.REPEATED_UNKNOWN_401);
        assertThat(calls.count).isEqualTo(3);
        assertThat(e.getTotalElapsed()).isEqualTo(Duration.ofMillis(1500)).isLessThan(POLICY.maxTotalWait());
    }

    @Test
    void unknown401LimitCountsOnlyConsecutiveOnes() {
        GraphApiException unknown401 = error(401, "UnknownError");
        Script<String> calls = new Script<>(unknown401, unknown401, error(404, "Request_ResourceNotFound"),
                unknown401, unknown401, "found");

        assertThat(executor.executeAfterCreate("read app", POLICY, calls)).isEqualTo("found");
    }

    @ParameterizedTest
    @CsvSource({
            "401, InvalidAuthenticationToken",
            "403, Authorization_RequestDenied",
            "403, Authentication_RequestFromNonPremiumTenantOrB2CTenant",
            "400, Request_BadRequest",
            "409, Conflict"
    })
    void permanentErrorsFailAtOnceInEveryMode(int status, String code) {
        GraphApiException permanent = error(status, code);
        Script<Item> calls = Script.always(permanent);

        for (ThrowingCallable call : List.<ThrowingCallable>of(
                () -> executor.execute("x", POLICY, calls),
                () -> executor.executeAfterCreate("x", POLICY, calls),
                () -> executor.waitUntilReady("x", POLICY, calls, Item::ready))) {
            calls.count = 0;
            GraphOperationException e = failureOf(call);

            assertThat(e.getStopReason()).isEqualTo(StopReason.NOT_RETRYABLE);
            assertThat(e.getLastError()).isSameAs(permanent);
            assertThat(e).hasCause(permanent);
            assertThat(calls.count).isEqualTo(1);
        }
        assertThat(sleeps).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"404, Request_ResourceNotFound", "401, UnknownError"})
    void propagationErrorsOnAStandardCallAreNotRetried(int status, String code) {
        Script<String> calls = Script.always(error(status, code));

        GraphOperationException e = failureOf(() -> executor.execute("read group", POLICY, calls));

        assertThat(e.getStopReason()).isEqualTo(StopReason.NOT_RETRYABLE);
        assertThat(calls.count).isEqualTo(1);
        assertThat(sleeps).isEmpty();
    }

    @Test
    void waitsExactlyAsLongAsRetryAfterAsks() {
        random = 0.99; // jitter must not change it
        Script<String> calls = new Script<>(throttled("3"), "ok");

        assertThat(executor.execute("list groups", POLICY, calls)).isEqualTo("ok");
        assertThat(sleeps).containsExactly(Duration.ofSeconds(3));
    }

    @Test
    void retryAfterMayExceedMaxDelay() {
        assertThat(executor.execute("x", POLICY, new Script<String>(throttled("20"), "ok"))).isEqualTo("ok");
        assertThat(sleeps).containsExactly(Duration.ofSeconds(20));
    }

    @Test
    void retryAfterZeroFallsBackToNormalBackoff() {
        executor.execute("x", POLICY, new Script<String>(throttled("0"), "ok"));

        assertThat(sleeps).containsExactly(Duration.ofMillis(500));
    }

    @ParameterizedTest
    @ValueSource(strings = {"31", "9223372036854775807"})
    void retryAfterBeyondTheBudgetFailsWithoutSleeping(String retryAfter) {
        GraphOperationException e = failureOf(
                () -> executor.execute("x", POLICY, Script.always(throttled(retryAfter))));

        assertThat(e.getStopReason()).isEqualTo(StopReason.TOTAL_WAIT_EXCEEDED);
        assertThat(e.getLastError().getContext().httpStatus()).isEqualTo(429);
        assertThat(sleeps).isEmpty();
    }

    @Test
    void aWaitThatEndsExactlyAtTheBudgetIsAllowed() {
        assertThat(executor.execute("x", POLICY, new Script<String>(throttled("30"), "ok"))).isEqualTo("ok");
    }

    @Test
    void timeSpentInsideCallsCountsTowardsTheBudget() {
        Supplier<String> slowCall = () -> {
            clock.advance(Duration.ofSeconds(28));
            throw throttled("3");
        };

        GraphOperationException e = failureOf(() -> executor.execute("x", POLICY, slowCall));

        assertThat(e.getStopReason()).isEqualTo(StopReason.TOTAL_WAIT_EXCEEDED);
        assertThat(e.getTotalElapsed()).isEqualTo(Duration.ofSeconds(28));
        assertThat(sleeps).isEmpty();
    }

    @Test
    void backoffDoublesUpToMaxDelayAndStopsWhenTheBudgetIsUsedUp() {
        Script<String> calls = Script.always(error(503, "ServiceUnavailable"));

        GraphOperationException e = failureOf(() -> executor.execute("x", POLICY, calls));

        assertThat(e.getStopReason()).isEqualTo(StopReason.TOTAL_WAIT_EXCEEDED);
        assertThat(sleeps).extracting(Duration::toMillis)
                .containsExactly(500L, 1000L, 2000L, 4000L, 5000L, 5000L, 5000L, 5000L);
        assertThat(calls.count).isEqualTo(9);
        assertThat(e.getTotalElapsed()).isEqualTo(Duration.ofMillis(27_500)); // 5s more would pass 30s
    }

    @Test
    void stopsAtMaxAttempts() {
        RetryPolicy threeAttempts = new RetryPolicy(
                Duration.ofMillis(500), Duration.ofSeconds(5), Duration.ofSeconds(30), 3, 3, 0);
        Script<String> calls = Script.always(networkError());

        GraphOperationException e = failureOf(() -> executor.execute("x", threeAttempts, calls));

        assertThat(e.getStopReason()).isEqualTo(StopReason.MAX_ATTEMPTS_REACHED);
        assertThat(calls.count).isEqualTo(3);
        assertThat(sleeps).hasSize(2);
    }

    @ParameterizedTest
    @CsvSource({"0.0, 400, 4000", "0.5, 500, 5000", "0.999999, 600, 5000"})
    void jitterVariesDelaysButNeverExceedsMaxDelay(double randomValue, long firstMillis, long cappedMillis) {
        random = randomValue;

        failureOf(() -> executor.execute("x", POLICY, Script.always(error(503, "ServiceUnavailable"))));

        assertThat(sleeps.getFirst()).isEqualTo(Duration.ofMillis(firstMillis));
        assertThat(sleeps.getLast()).isEqualTo(Duration.ofMillis(cappedMillis));
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void waitUntilReadyHandlesMissingThenIncompleteThenReady(CapturedOutput output) {
        Script<Item> calls = new Script<>(
                error(404, "Request_ResourceNotFound"), new Item(false), new Item(true));

        Item result = executor.waitUntilReady("wait for app", POLICY, calls, Item::ready);

        assertThat(result.ready()).isTrue();
        assertThat(calls.count).isEqualTo(3);
        assertThat(sleeps).hasSize(2);
        assertThat(output).contains("'wait for app' succeeded on attempt 3 after PT1.5S");
    }

    @Test
    void waitUntilReadyGivesUpOnAnObjectThatNeverBecomesReady() {
        GraphOperationException e = failureOf(() -> executor.waitUntilReady(
                "wait for app", POLICY, Script.always(new Item(false)), Item::ready));

        assertThat(e.getStopReason()).isEqualTo(StopReason.TOTAL_WAIT_EXCEEDED);
        assertThat(e.getLastError()).isNull();
        assertThat(e).hasMessageContaining("not ready yet");
    }

    @Test
    void waitUntilReadyTreatsAnEmptyAnswerAsNotReady() {
        Script<Item> calls = new Script<>(null, new Item(true));

        assertThat(executor.waitUntilReady("x", POLICY, calls, Item::ready)).isEqualTo(new Item(true));
    }

    @Test
    void failureExplainsEveryAttempt() {
        Script<Item> calls = new Script<>(error(404, "Request_ResourceNotFound"), new Item(false),
                networkError(), error(403, "Authorization_RequestDenied"));

        GraphOperationException e = failureOf(
                () -> executor.waitUntilReady("wait for app", POLICY, calls, Item::ready));

        assertThat(e.getOperationName()).isEqualTo("wait for app");
        assertThat(e.getAttempts()).extracting(RetryAttemptRecord::outcome).containsExactly(
                "TRANSIENT_PROPAGATION (HTTP 404)", "not ready yet",
                "TRANSIENT_INFRA (no response)", "PERMANENT_PERMISSION (HTTP 403)");
        assertThat(e.getAttempts().subList(0, 3)).containsExactly(
                new RetryAttemptRecord(1, Duration.ZERO, TRANSIENT_PROPAGATION, 404, Duration.ofMillis(500)),
                new RetryAttemptRecord(2, Duration.ofMillis(500), null, null, Duration.ofSeconds(1)),
                new RetryAttemptRecord(3, Duration.ofMillis(1500), TRANSIENT_INFRA, null, Duration.ofSeconds(2)));
        assertThat(e.getAttempts().getLast().nextDelay()).isNull();
        assertThat(e).hasMessageContainingAll("wait for app", "4 attempt(s)", "NOT_RETRYABLE",
                "Authorization_RequestDenied", "req-1");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void logsEachRetryWithItsDiagnostics(CapturedOutput output) {
        executor.execute("list groups", POLICY, new Script<String>(throttled("3"), "ok"));

        assertThat(output).contains("'list groups' attempt 1: TRANSIENT_INFRA (HTTP 429), "
                + "code=TooManyRequests, request-id=req-1, next attempt in PT3S");
    }

    @Test
    void interruptionStopsRetryingAndKeepsTheInterruptFlag() {
        GraphRetryExecutor interrupted = new GraphRetryExecutor(
                duration -> { throw new InterruptedException(); }, clock, () -> 0.5);
        Script<String> calls = Script.always(error(503, "ServiceUnavailable"));

        GraphOperationException e = failureOf(() -> interrupted.execute("x", POLICY, calls));

        assertThat(Thread.interrupted()).isTrue(); // also clears the flag for the next test
        assertThat(e.getStopReason()).isEqualTo(StopReason.INTERRUPTED);
        assertThat(calls.count).isEqualTo(1);
    }

    @Test
    void otherExceptionsPassThroughUntouched() {
        assertThatIllegalStateException().isThrownBy(() -> executor.execute("x", POLICY, () -> {
            throw new IllegalStateException("not signed in");
        })).withMessage("not signed in");
        assertThat(sleeps).isEmpty();
    }

    private void fakeSleep(Duration duration) {
        sleeps.add(duration);
        clock.advance(duration);
    }

    private GraphApiException error(int status, String code) {
        return error(status, code, new HttpHeaders());
    }

    private GraphApiException throttled(String retryAfter) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("Retry-After", retryAfter);
        return error(429, "TooManyRequests", headers);
    }

    /** Uses the real classifier, so these tests also cover how Step 2 and Step 3 work together. */
    private GraphApiException error(int status, String code, HttpHeaders headers) {
        headers.set("request-id", "req-1");
        return classifier.fromResponse(HttpMethod.GET, "/v1.0/x", "client-1", status, headers,
                "{\"error\": {\"code\": \"" + code + "\", \"message\": \"some message\"}}");
    }

    private GraphApiException networkError() {
        return classifier.fromTransportError(HttpMethod.GET, "/v1.0/x", "client-1", new SocketTimeoutException());
    }

    private static GraphOperationException failureOf(ThrowingCallable call) {
        GraphOperationException e = catchThrowableOfType(GraphOperationException.class, call);
        assertThat(e).isNotNull();
        return e;
    }

    /** Plays back results in order: exceptions are thrown, anything else is returned. */
    private static class Script<T> implements Supplier<T> {

        private final Iterator<Object> steps;
        private int count;

        Script(Object... steps) {
            this(Arrays.asList(steps).iterator());
        }

        private Script(Iterator<Object> steps) {
            this.steps = steps;
        }

        static <T> Script<T> always(Object step) {
            return new Script<>(Stream.generate(() -> step).iterator());
        }

        @Override
        @SuppressWarnings("unchecked")
        public T get() {
            count++;
            Object step = steps.next();
            if (step instanceof GraphApiException e) {
                throw e;
            }
            return (T) step;
        }
    }

    private static class FakeClock extends Clock {

        private Instant now = Instant.parse("2026-01-05T12:00:00Z");

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}
