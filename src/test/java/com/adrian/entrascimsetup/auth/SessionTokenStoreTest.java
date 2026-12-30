package com.adrian.entrascimsetup.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** Handing the sign-in over to another thread. The queue stands for a thread without a web request. */
class SessionTokenStoreTest {

    private Instant now = Instant.parse("2026-12-30T12:00:00Z");
    private final SessionTokenStore store = new SessionTokenStore(new Clock() {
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
    });
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final List<Runnable> queue = new ArrayList<>();
    private final List<String> seen = new ArrayList<>();

    @BeforeEach
    void startRequest() {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    @AfterEach
    void endRequest() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void theTaskHasTheSignInButOnlyWhileItRuns() {
        signIn();
        store.carryTo(queue::add).execute(() -> seen.add(store.getAccessToken()));
        endRequest();
        assertThat(store.current()).isEmpty();

        queue.getFirst().run();

        assertThat(seen).containsExactly("admin-token");
        assertThat(store.current()).as("not left behind for the thread's next task").isEmpty();
    }

    @Test
    void theSignInIsAlsoRemovedAfterAFailure() {
        signIn();
        store.carryTo(queue::add).execute(() -> {
            throw new IllegalStateException("task failed");
        });
        endRequest();

        assertThatThrownBy(() -> queue.getFirst().run()).hasMessage("task failed");

        assertThat(store.current()).isEmpty();
    }

    @Test
    void anExpiredSignInIsNotUsedInTheBackgroundEither() {
        signIn();
        store.carryTo(queue::add).execute(store::getAccessToken);
        endRequest();
        now = now.plusSeconds(3600);

        assertThatThrownBy(() -> queue.getFirst().run()).isInstanceOf(NotSignedInException.class);
    }

    @Test
    void withoutASignInNothingIsHandedOver() {
        Executor target = queue::add;

        assertThatThrownBy(() -> store.carryTo(target)).isInstanceOf(NotSignedInException.class);
    }

    private void signIn() {
        store.save(request.getSession(), new SignedInToken("admin-token", now.plusSeconds(3600), List.of()));
    }
}
