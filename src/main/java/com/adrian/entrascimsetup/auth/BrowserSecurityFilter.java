package com.adrian.entrascimsetup.auth;

import com.adrian.entrascimsetup.config.EntraProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/**
 * Protects the admin page and its requests, before anything else sees them:
 * <ul>
 *   <li>The tunnel makes the whole app public, but through it only the SCIM receiver may be used.</li>
 *   <li>Another page in the admin's browser must not be able to start changes with the admin's sign-in.</li>
 *   <li>Every answer tells the browser to be strict, for example not to show our page inside another one.</li>
 * </ul>
 * The SCIM receiver has its own protection, the bearer token.
 */
@Component
class BrowserSecurityFilter extends OncePerRequestFilter {

    /** Only our own files may run or be contacted, so injected code could neither start nor send data away. */
    private static final String CONTENT_SECURITY_POLICY = "default-src 'none'; script-src 'self'; style-src 'self'; "
            + "connect-src 'self'; img-src data:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'";

    private static final String SCIM_PATH = "/scim/v2";
    private static final String OUR_PAGE_HEADER = "X-Requested-With";
    private static final Set<String> READING = Set.of("GET", "HEAD", "OPTIONS");
    /** Added by tunnels and proxies. A browser on this computer talks to us directly. */
    private static final List<String> PROXY_HEADERS = List.of("CF-Connecting-IP", "X-Forwarded-For", "Forwarded");

    private final String adminHost;
    private final JsonMapper jsonMapper;

    /** The admin has to come back to the redirect address to sign in, so the page is only useful there. */
    BrowserSecurityFilter(EntraProperties entra, JsonMapper jsonMapper) {
        this.adminHost = Objects.requireNonNull(URI.create(entra.redirectUri()).getHost(),
                "ENTRA_REDIRECT_URI must contain a host name");
        this.jsonMapper = jsonMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        response.setHeader("Content-Security-Policy", CONTENT_SECURITY_POLICY);
        response.setHeader("X-Frame-Options", "DENY"); // the same as frame-ancestors, for old browsers
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Referrer-Policy", "no-referrer");

        if (!isForScimReceiver(request)) {
            if (!isOnAdminAddress(request)) {
                refuse(response, "scim_only", "Only the SCIM receiver is available at this address.");
                return;
            }
            if (!READING.contains(request.getMethod()) && !isFromOurPage(request)) {
                refuse(response, "not_from_our_page", "Requests that change something need the header "
                        + OUR_PAGE_HEADER + ": fetch");
                return;
            }
        }
        chain.doFilter(request, response);
    }

    /** The address as sent and as understood by the server must agree, so "/scim/v2/../../api" does not count. */
    private static boolean isForScimReceiver(HttpServletRequest request) {
        String understood = request.getServletPath() + Objects.requireNonNullElse(request.getPathInfo(), "");
        return Stream.of(request.getRequestURI(), understood)
                .allMatch(path -> path.equals(SCIM_PATH) || path.startsWith(SCIM_PATH + "/"));
    }

    private boolean isOnAdminAddress(HttpServletRequest request) {
        boolean cameThroughProxy = PROXY_HEADERS.stream().anyMatch(name -> request.getHeader(name) != null);
        return adminHost.equalsIgnoreCase(request.getServerName())
                && !("localhost".equalsIgnoreCase(adminHost) && cameThroughProxy);
    }

    /**
     * A page from another address can send our cookie along, but for an extra header the browser first asks
     * us for permission, which we never give. "Origin" would not work here: "no-referrer" can turn it into "null".
     */
    private static boolean isFromOurPage(HttpServletRequest request) {
        String value = request.getHeader(OUR_PAGE_HEADER);
        return value != null && !value.isBlank();
    }

    private void refuse(HttpServletResponse response, String error, String message) throws IOException {
        response.setStatus(HttpStatus.FORBIDDEN.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getOutputStream().write(jsonMapper.writeValueAsBytes(new ErrorResponse(error, message)));
    }
}
