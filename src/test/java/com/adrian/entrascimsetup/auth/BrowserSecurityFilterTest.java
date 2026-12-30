package com.adrian.entrascimsetup.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.adrian.entrascimsetup.MockMicrosoft;
import com.adrian.entrascimsetup.scim.ScimTokenService;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/** Uses the real web server and raw requests: HTTP clients would tidy up the odd addresses tested here. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "app.resource-prefix=adrian-",
        "entra.tenant-id=test-tenant",
        "entra.client-id=test-client",
        "entra.client-secret=test-secret",
        "entra.redirect-uri=http://localhost:8080/auth/callback",
        "graph.base-url=https://graph.invalid/v1.0",
        "scim.public-base-url=https://scim.invalid",
        "scim.target-domain="
})
@Import(MockMicrosoft.class)
class BrowserSecurityFilterTest {

    private static final String LOCAL = "localhost:8080";
    private static final String TUNNEL = "something.trycloudflare.com";
    private static final String OUR_PAGE = "X-Requested-With: fetch";

    @LocalServerPort
    private int port;
    @Autowired
    private ScimTokenService tokens;

    // ---- the tunnel ----

    @ParameterizedTest
    @ValueSource(strings = {"/", "/index.html", "/app.js", "/auth/login", "/auth/status", "/auth/callback?state=x",
            "/api/scim/users", "/api/entra/setup/latest", "/unknown", "/scim", "/scim/v2x", "/SCIM/v2/Users"})
    void theTunnelDoesNotLeadToTheAdminPage(String path) throws IOException {
        String response = send("GET", path, TUNNEL);

        assertThat(response).startsWith("HTTP/1.1 403").contains("scim_only");
        assertThat(response).as("nobody can fill our memory with sessions").doesNotContain("Set-Cookie");
    }

    /** Whether these are refused or not found does not matter, as long as they lead nowhere. */
    @ParameterizedTest
    @ValueSource(strings = {"/scim/v2/../../auth/status", "/scim/v2/..;/..;/auth/status",
            "/scim/v2/%2e%2e/%2e%2e/auth/status", "/scim/v2/..%2f..%2fauth/status", "/scim/v2/;/../../auth/status",
            "//auth/status", "/scim/v2/../../index.html", "/auth/status;/scim/v2/", "/auth/status/..;/scim/v2/Users"})
    void theTunnelCannotBeTrickedWithOddAddresses(String path) throws IOException {
        assertThat(send("GET", path, TUNNEL)).doesNotStartWith("HTTP/1.1 2").doesNotStartWith("HTTP/1.1 3")
                .doesNotContain("authenticated").doesNotContain("Set-Cookie");
    }

    @ParameterizedTest
    @ValueSource(strings = {"CF-Connecting-IP: 203.0.113.7", "X-Forwarded-For: 203.0.113.7", "Forwarded: for=203.0.113.7"})
    void aTunnelThatPretendsToBeLocalhostIsRecognised(String header) throws IOException {
        assertThat(send("GET", "/auth/status", LOCAL, header)).startsWith("HTTP/1.1 403");
    }

    @Test
    void entraStillReachesTheScimReceiverThroughTheTunnel() throws IOException {
        String token = "Authorization: Bearer " + tokens.generateAndActivate().token();

        assertThat(send("GET", "/scim/v2/Users", TUNNEL)).startsWith("HTTP/1.1 401").contains("application/scim+json");
        assertThat(send("GET", "/scim/v2/Users", TUNNEL, token, "CF-Connecting-IP: 203.0.113.7"))
                .startsWith("HTTP/1.1 200");
        // Entra knows nothing of the header that our own page sends.
        String created = sendBody("POST", "/scim/v2/Users", TUNNEL, "{\"userName\": \"adrian-tunnel@example.com\"}", token,
                "Content-Type: application/scim+json");
        assertThat(created).startsWith("HTTP/1.1 201");
        String id = created.replaceAll("(?s).*\"id\":\"([^\"]+)\".*", "$1");
        assertThat(sendBody("PATCH", "/scim/v2/Users/" + id, TUNNEL, """
                {"Operations": [{"op": "Replace", "path": "active", "value": "False"}]}""", token,
                "Content-Type: application/scim+json")).startsWith("HTTP/1.1 200");
        assertThat(send("DELETE", "/scim/v2/Users/" + id, TUNNEL, token)).startsWith("HTTP/1.1 204");
    }

    @ParameterizedTest
    @ValueSource(strings = {"localhost", "localhost:8080", "localhost:1234", "LOCALHOST"})
    void theAdminPageWorksOnTheAddressUsedForSigningIn(String host) throws IOException {
        assertThat(send("GET", "/", host)).startsWith("HTTP/1.1 200").contains("Run One-Click SCIM Setup");
        assertThat(send("GET", "/auth/status", host)).startsWith("HTTP/1.1 200").contains("\"authenticated\":false");
        assertThat(send("GET", "/auth/login", host)).startsWith("HTTP/1.1 302").contains("Set-Cookie");
    }

    // ---- requests started by other pages ----

    @ParameterizedTest
    @CsvSource({"POST, /api/entra/setup/run", "POST, /api/entra/setup/fallback-token", "POST, /api/scim/token/generate",
            "POST, /api/entra/steps/app", "DELETE, /api/entra/cleanup", "POST, /auth/logout"})
    void changesNeedTheHeaderThatOnlyOurPageCanSend(String method, String path) throws IOException {
        assertThat(send(method, path, LOCAL)).startsWith("HTTP/1.1 403").contains("not_from_our_page");
        assertThat(send(method, path, LOCAL, "X-Requested-With: ")).startsWith("HTTP/1.1 403");
        assertThat(send(method, path, LOCAL, OUR_PAGE)).doesNotStartWith("HTTP/1.1 403"); // 401 or 204
    }

    /** The browser asks first whether another page may send the header. It must not get a yes. */
    @Test
    void otherPagesGetNoPermissionToSendTheHeader() throws IOException {
        String answer = send("OPTIONS", "/api/entra/setup/run", LOCAL, "Origin: http://localhost:3000",
                "Access-Control-Request-Method: POST", "Access-Control-Request-Headers: x-requested-with");

        assertThat(answer.toLowerCase()).doesNotContain("access-control-allow");
    }

    // ---- headers ----

    @ParameterizedTest
    @ValueSource(strings = {"/", "/app.js", "/auth/status", "/auth/login", "/api/scim/users", "/unknown", "/scim/v2/Users"})
    void everyAnswerCarriesTheSecurityHeaders(String path) throws IOException {
        for (String host : new String[] {LOCAL, TUNNEL}) {
            assertThat(send("GET", path, host))
                    .containsOnlyOnce("Content-Security-Policy: default-src 'none'; script-src 'self'")
                    .contains("frame-ancestors 'none'")
                    .containsOnlyOnce("X-Frame-Options: DENY")
                    .containsOnlyOnce("X-Content-Type-Options: nosniff")
                    .containsOnlyOnce("Referrer-Policy: no-referrer");
        }
    }

    private String send(String method, String path, String host, String... headers) throws IOException {
        return sendBody(method, path, host, "", headers);
    }

    private String sendBody(String method, String path, String host, String body, String... headers) throws IOException {
        StringBuilder request = new StringBuilder(method + " " + path + " HTTP/1.1\r\nHost: " + host
                + "\r\nConnection: close\r\nContent-Length: " + body.length() + "\r\n");
        for (String header : headers) {
            request.append(header).append("\r\n");
        }
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port)) {
            socket.setSoTimeout(10_000);
            socket.getOutputStream().write((request + "\r\n" + body).getBytes(StandardCharsets.US_ASCII));
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
