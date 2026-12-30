package com.adrian.entrascimsetup.setup;

import com.adrian.entrascimsetup.config.RetryProperties;
import com.adrian.entrascimsetup.graph.GraphApiException;
import com.adrian.entrascimsetup.graph.GraphErrorCategory;
import com.adrian.entrascimsetup.retry.GraphRetryExecutor;
import com.adrian.entrascimsetup.safety.ResourceNamingGuard;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** The safe way to create something in Entra: never twice, and only done once it is really usable. */
@Component
class ResourceCreator {

    private final GraphRetryExecutor retry;
    private final RetryProperties policies;
    private final ResourceNamingGuard guard;

    ResourceCreator(GraphRetryExecutor retry, RetryProperties policies, ResourceNamingGuard guard) {
        this.retry = retry;
        this.policies = policies;
        this.guard = guard;
    }

    /** @param attempts how often we had to ask before the new object was readable */
    record Ready<T>(T value, int attempts) {
    }

    /**
     * Sends a create request. It is only repeated if Graph clearly did not do it (e.g. 429). After a
     * timeout or server error the object may exist without being visible yet, so repeating could
     * create a second one.
     *
     * @param kind "app" or "group", for logs and error messages
     */
    <T> T create(String kind, String name, Supplier<T> request) {
        guard.requireAllowed(name);
        return retry.execute("create " + kind, policies.standard(),
                () -> stopIfOutcomeUnknown(kind, name, request));
    }

    /**
     * Like {@link #create}, for something inside an object that may be only seconds old. Until that
     * object is visible everywhere, Graph answers 404 or an unexplained 401. Then nothing was created,
     * so trying again is safe.
     *
     * @param ownerName name of the object it is created in
     */
    <T> T createInNewObject(String kind, String ownerName, Supplier<T> request) {
        guard.requireAllowed(ownerName);
        return retry.executeAfterCreate("create " + kind, policies.postCreate(),
                () -> stopIfOutcomeUnknown(kind, ownerName, request));
    }

    private static <T> T stopIfOutcomeUnknown(String kind, String name, Supplier<T> request) {
        try {
            return request.get();
        } catch (GraphApiException e) {
            Integer status = e.getContext().httpStatus();
            if (e.getCategory() == GraphErrorCategory.TRANSIENT_INFRA && (status == null || status >= 500)) {
                throw new SetupStepException(HttpStatus.BAD_GATEWAY, "create_outcome_unknown",
                        "It is unclear whether the " + kind + " for '" + name + "' was created. Wait a minute, then "
                                + "run this step again: it will use the " + kind + " if it exists.", e);
            }
            throw e;
        }
    }

    /**
     * Waits until a new object can be read by its ID, and then until the search finds it too. The
     * next run relies on the search; without this it could create a duplicate.
     */
    <T> Ready<T> waitUntilUsable(String kind, Supplier<T> readById, Predicate<T> isComplete,
                                 Supplier<List<T>> searchByName, Predicate<T> isSameObject) {
        AtomicInteger attempts = new AtomicInteger();
        T ready = retry.waitUntilReady("wait for new " + kind, policies.postCreate(), () -> {
            attempts.incrementAndGet();
            return readById.get();
        }, isComplete);
        retry.waitUntilReady("wait until new " + kind + " can be found by name", policies.postCreate(),
                searchByName, found -> found.stream().anyMatch(isSameObject));
        return new Ready<>(ready, attempts.get());
    }

    static boolean isPresent(String value) {
        return value != null && !value.isBlank();
    }
}
