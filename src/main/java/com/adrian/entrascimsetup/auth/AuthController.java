package com.adrian.entrascimsetup.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriUtils;

/** Signs the admin in with Microsoft (OAuth authorization code flow with PKCE). */
@RestController
class AuthController {

    private static final Logger log = LoggerFactory.getLogger(AuthController.class);
    private static final String PENDING = PendingSignIn.class.getName();

    private final EntraOAuthClient oauthClient;
    private final SessionTokenStore tokenStore;

    AuthController(EntraOAuthClient oauthClient, SessionTokenStore tokenStore) {
        this.oauthClient = oauthClient;
        this.tokenStore = tokenStore;
    }

    /** What the browser may know about the sign-in. Never contains the token. */
    record AuthStatus(boolean authenticated, Instant expiresAt, List<String> scopes) {
    }

    @GetMapping("/auth/login")
    ResponseEntity<Void> login(HttpSession session) {
        PendingSignIn pending = PendingSignIn.create();
        session.setAttribute(PENDING, pending);
        return redirectTo(oauthClient.authorizeUri(pending));
    }

    @GetMapping("/auth/callback")
    ResponseEntity<Void> callback(@RequestParam(required = false) String state,
                                  @RequestParam(required = false) String code,
                                  @RequestParam(required = false) String error,
                                  @RequestParam(name = "error_description", required = false) String errorDescription,
                                  HttpServletRequest request) {
        PendingSignIn pending = takePending(request.getSession(false));
        // Checked first, so nothing else in the URL is trusted unless this browser started the sign-in.
        if (pending == null || !pending.hasState(state)) {
            throw new SignInException("invalid_state",
                    "This sign-in was not started in this browser, or was already used. Please sign in again.");
        }
        if (error != null) {
            throw SignInException.fromMicrosoft(error, errorDescription == null ? "No description" : errorDescription);
        }
        if (code == null || code.isBlank()) {
            throw new SignInException("missing_code", "Microsoft did not send a sign-in code. Please sign in again.");
        }

        SignedInToken token = oauthClient.redeemCode(code, pending);
        request.changeSessionId(); // a session id known before sign-in must not become a signed-in one
        tokenStore.save(request.getSession(), token);
        log.info("Admin signed in: {}", token);
        return redirectTo(URI.create("/")); // also removes the code from the address bar
    }

    @GetMapping("/auth/status")
    AuthStatus status() {
        return tokenStore.current()
                .map(token -> new AuthStatus(true, token.expiresAt(), token.scopes()))
                .orElseGet(() -> new AuthStatus(false, null, List.of()));
    }

    /** Forgets the token here. The admin stays signed in to Microsoft itself. */
    @PostMapping("/auth/logout")
    ResponseEntity<Void> logout(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        return ResponseEntity.noContent().build();
    }

    /** The admin is looking at a browser page here, so the dashboard shows the problem instead of raw JSON. */
    @ExceptionHandler
    ResponseEntity<Void> handle(SignInException e) {
        String message = e.getMessage().strip().replaceAll("\\s+", " "); // Microsoft's text has line breaks
        log.warn("Sign-in failed: error={} message={}", e.getErrorCode(), message);
        return redirectTo(URI.create("/?authError=" + UriUtils.encode(e.getBrowserMessage(), StandardCharsets.UTF_8)));
    }

    /** Each started sign-in can be finished only once. */
    private static PendingSignIn takePending(HttpSession session) {
        if (session == null) {
            return null;
        }
        PendingSignIn pending = (PendingSignIn) session.getAttribute(PENDING);
        session.removeAttribute(PENDING);
        return pending;
    }

    private static ResponseEntity<Void> redirectTo(URI uri) {
        return ResponseEntity.status(HttpStatus.FOUND).location(uri).build();
    }
}
