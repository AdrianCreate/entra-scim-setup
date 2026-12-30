package com.adrian.entrascimsetup.auth;

import com.adrian.entrascimsetup.graph.GraphTokenProvider;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.util.Optional;
import java.util.concurrent.Executor;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Keeps the token in the HTTP session of the admin who signed in, so other visitors of this app
 * cannot use it. It is held in memory only and is gone after a restart.
 *
 * <p>Works only on the thread that handles the admin's web request. Elsewhere nobody is signed in, unless
 * the work was handed over with {@link #carryTo}.
 */
@Component
public class SessionTokenStore implements GraphTokenProvider {

    private static final String ATTRIBUTE = SignedInToken.class.getName();

    private final Clock clock;
    private final ThreadLocal<SignedInToken> carried = new ThreadLocal<>();

    SessionTokenStore(Clock clock) {
        this.clock = clock;
    }

    void save(HttpSession session, SignedInToken token) {
        session.setAttribute(ATTRIBUTE, token);
    }

    /**
     * Lets the current admin's work continue on another thread. The token is only lent to that thread while
     * the task runs. It is neither renewed nor taken back: a task may finish after a logout.
     *
     * @return runs tasks on the target with the current admin's sign-in
     * @throws NotSignedInException if nobody is signed in now
     */
    public Executor carryTo(Executor target) {
        SignedInToken token = current().orElseThrow(NotSignedInException::new);
        return task -> target.execute(() -> {
            carried.set(token);
            try {
                task.run();
            } finally {
                carried.remove(); // the thread is reused, and its next task may belong to someone else
            }
        });
    }

    /** @return the current admin's token, or empty if not signed in or expired */
    Optional<SignedInToken> current() {
        return Optional.ofNullable(carried.get()).or(SessionTokenStore::fromSession)
                .filter(token -> token.isUsableAt(clock.instant()));
    }

    private static Optional<SignedInToken> fromSession() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return Optional.empty();
        }
        HttpSession session = attributes.getRequest().getSession(false);
        if (session == null || !(session.getAttribute(ATTRIBUTE) instanceof SignedInToken token)) {
            return Optional.empty();
        }
        return Optional.of(token);
    }

    @Override
    public String getAccessToken() {
        return current().orElseThrow(NotSignedInException::new).accessToken();
    }
}
