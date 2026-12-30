package com.adrian.entrascimsetup.scim;

import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** The received users and the latest requests. In memory only, so both are gone after a restart. */
@Component
class ScimStore {

    static final int MAX_EVENTS = 200;

    private final Map<String, ScimUser> users = new ConcurrentHashMap<>();
    private final Deque<ScimEvent> events = new ArrayDeque<>();

    record Update(ScimUser before, ScimUser after) {
    }

    Optional<ScimUser> find(String id) {
        return Optional.ofNullable(users.get(id));
    }

    /** Oldest first. */
    List<ScimUser> all() {
        return users.values().stream()
                .sorted(Comparator.comparing(ScimUser::createdAt).thenComparing(ScimUser::id))
                .toList();
    }

    // Writes are synchronized: checking that a name is free and then taking it must not be interrupted.

    synchronized void create(ScimUser user) {
        requireFreeUserName(user);
        users.put(user.id(), user);
    }

    synchronized Update update(String id, UnaryOperator<ScimUser> change) {
        ScimUser before = find(id).orElseThrow(() -> ScimException.userNotFound(id));
        ScimUser after = change.apply(before);
        requireFreeUserName(after);
        users.put(id, after);
        return new Update(before, after);
    }

    synchronized ScimUser delete(String id) {
        ScimUser removed = users.remove(id);
        if (removed == null) {
            throw ScimException.userNotFound(id);
        }
        return removed;
    }

    private void requireFreeUserName(ScimUser user) {
        boolean taken = users.values().stream()
                .anyMatch(other -> !other.id().equals(user.id()) && other.userName().equalsIgnoreCase(user.userName()));
        if (taken) {
            throw new ScimException(HttpStatus.CONFLICT, "uniqueness",
                    "A user with userName '" + user.userName() + "' already exists");
        }
    }

    void record(ScimEvent event) {
        synchronized (events) {
            if (events.size() == MAX_EVENTS) {
                events.removeFirst();
            }
            events.addLast(event);
        }
    }

    /** Oldest first. */
    List<ScimEvent> events() {
        synchronized (events) {
            return List.copyOf(events);
        }
    }
}
