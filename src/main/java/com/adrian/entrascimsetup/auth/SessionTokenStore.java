package com.adrian.entrascimsetup.auth;

import com.adrian.entrascimsetup.graph.GraphTokenProvider;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Keeps the token in the HTTP session of the admin who signed in, so other visitors of this app
 * cannot use it. It is held in memory only and is gone after a restart.
 *
 * <p>Works only on the thread that handles the admin's web request. Elsewhere, nobody is signed in.
 */
@Component
class SessionTokenStore implements GraphTokenProvider {

    private static final String ATTRIBUTE = SignedInToken.class.getName();

    private final Clock clock;

    SessionTokenStore(Clock clock) {
        this.clock = clock;
    }

    void save(HttpSession session, SignedInToken token) {
        session.setAttribute(ATTRIBUTE, token);
    }

    /** @return the current admin's token, or empty if not signed in or expired */
    Optional<SignedInToken> current() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return Optional.empty();
        }
        HttpSession session = attributes.getRequest().getSession(false);
        if (session == null || !(session.getAttribute(ATTRIBUTE) instanceof SignedInToken token)) {
            return Optional.empty();
        }
        return Optional.of(token).filter(t -> t.isUsableAt(clock.instant()));
    }

    @Override
    public String getAccessToken() {
        return current().orElseThrow(NotSignedInException::new).accessToken();
    }
}
