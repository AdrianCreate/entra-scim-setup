package com.adrian.entrascimsetup.scim;

import com.adrian.entrascimsetup.scim.ScimEvent.Operation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Checks the token before every SCIM request, and records every request in the event log. */
@Component
class ScimRequestGuard implements HandlerInterceptor, WebMvcConfigurer {

    private static final Logger log = LoggerFactory.getLogger(ScimRequestGuard.class);
    private static final String DETAILS = ScimRequestGuard.class.getName();
    private static final String BEARER = "Bearer ";

    private final ScimTokenService tokens;
    private final ScimStore store;
    private final Clock clock;

    ScimRequestGuard(ScimTokenService tokens, ScimStore store, Clock clock) {
        this.tokens = tokens;
        this.store = store;
        this.clock = clock;
    }

    private record Details(Operation operation, String userId, String userName, Boolean active) {
    }

    /** Lets the controller say more about the request than its method and path do. */
    static void describe(HttpServletRequest request, Operation operation, ScimUser user) {
        request.setAttribute(DETAILS, new Details(operation, user.id(), user.userName(), user.active()));
    }

    static void describeSearch(HttpServletRequest request, Operation operation, String userName) {
        request.setAttribute(DETAILS, new Details(operation, null, userName, null));
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns(ScimController.PATH + "/**");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        boolean hasBearer = header != null && header.regionMatches(true, 0, BEARER, 0, BEARER.length());
        if (hasBearer && tokens.isValid(header.substring(BEARER.length()).strip())) {
            return true;
        }
        record(request, new Details(Operation.AUTH_FAILED, null, null, null), HttpStatus.UNAUTHORIZED.value());
        throw new ScimException(HttpStatus.UNAUTHORIZED, null, "Missing or invalid bearer token");
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler,
                                Exception e) {
        Details details = request.getAttribute(DETAILS) instanceof Details described
                ? described : new Details(defaultOperation(request.getMethod()), null, null, null);
        record(request, details, response.getStatus());
    }

    private void record(HttpServletRequest request, Details details, int status) {
        store.record(new ScimEvent(clock.instant(), request.getMethod(), request.getRequestURI(),
                details.operation(), details.userId(), details.userName(), details.active(), status));
        log.info("SCIM {} {} {} -> {}", details.operation(), request.getMethod(), request.getRequestURI(), status);
    }

    private static Operation defaultOperation(String method) {
        return switch (method) {
            case "POST" -> Operation.CREATE;
            case "PUT", "PATCH" -> Operation.UPDATE;
            case "DELETE" -> Operation.DELETE;
            default -> Operation.READ;
        };
    }
}
