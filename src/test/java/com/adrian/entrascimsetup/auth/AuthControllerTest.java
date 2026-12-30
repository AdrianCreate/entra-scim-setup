package com.adrian.entrascimsetup.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.adrian.entrascimsetup.MockMicrosoft;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;

@SpringBootTest(properties = {
        "app.resource-prefix=adrian-",
        "entra.tenant-id=test-tenant",
        "entra.client-id=test-client",
        "entra.client-secret=" + AuthControllerTest.CLIENT_SECRET,
        "entra.redirect-uri=http://localhost:8080/auth/callback",
        "entra.login-base-url=https://login.invalid",
        "entra.scopes=User.Read,Group.ReadWrite.All",
        "graph.base-url=https://graph.invalid/v1.0",
        "scim.public-base-url=https://scim.invalid",
        "scim.target-domain="
})
@AutoConfigureMockMvc
@Import(MockMicrosoft.class)
@ExtendWith(OutputCaptureExtension.class)
class AuthControllerTest {

    static final String CLIENT_SECRET = "fake~client.secret+1";
    private static final String ACCESS_TOKEN = "fake-access-token";
    private static final String TOKEN_URL = "https://login.invalid/test-tenant/oauth2/v2.0/token";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private MockRestServiceServer microsoft;

    private final MockHttpSession session = new MockHttpSession();

    @BeforeEach
    void reset() {
        microsoft.reset();
    }

    @AfterEach
    void onlyExpectedCallsWereMade() {
        microsoft.verify();
    }

    @Test
    void loginRedirectsToMicrosoftWithStateAndPkce() throws Exception {
        URI location = startSignIn();

        assertThat(location).hasScheme("https").hasHost("login.invalid").hasPath("/test-tenant/oauth2/v2.0/authorize");
        assertThat(location.getRawQuery())
                .contains("redirect_uri=http%3A%2F%2Flocalhost%3A8080%2Fauth%2Fcallback")
                .contains("scope=User.Read%20Group.ReadWrite.All");
        PendingSignIn pending = (PendingSignIn) session.getAttribute(PendingSignIn.class.getName());
        assertThat(queryOf(location))
                .containsEntry("client_id", "test-client")
                .containsEntry("response_type", "code")
                .containsEntry("code_challenge_method", "S256")
                .containsEntry("code_challenge", pending.codeChallenge())
                .containsEntry("state", pending.state());
        assertThat(location.toString()).doesNotContain(pending.codeVerifier()).doesNotContain("secret");
    }

    @Test
    void successfulCallbackStoresTheTokenOnlyOnTheServer() throws Exception {
        Logger rootLogger = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        Level originalLevel = rootLogger.getLevel();
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        rootLogger.addAppender(logs);
        rootLogger.setLevel(Level.TRACE); // also catches secrets leaked by Spring's own logging
        try {
            String state = queryOf(startSignIn()).get("state");
            String verifier = ((PendingSignIn) session.getAttribute(PendingSignIn.class.getName())).codeVerifier();
            String sessionIdBefore = session.getId();
            microsoft.expect(requestTo(TOKEN_URL))
                    .andExpect(method(HttpMethod.POST))
                    .andExpect(content().formDataContains(Map.of(
                            "grant_type", "authorization_code",
                            "code", "the-code",
                            "client_id", "test-client",
                            "client_secret", CLIENT_SECRET,
                            "redirect_uri", "http://localhost:8080/auth/callback",
                            "code_verifier", verifier)))
                    .andRespond(withSuccess("""
                            {"token_type": "Bearer", "access_token": "%s", "expires_in": 3600,
                             "scope": "User.Read Group.ReadWrite.All"}""".formatted(ACCESS_TOKEN),
                            MediaType.APPLICATION_JSON));

            MvcResult callback = mvc.perform(get("/auth/callback").session(session)
                            .param("state", state).param("code", "the-code"))
                    .andExpect(status().isFound())
                    .andExpect(redirectedUrl("/"))
                    .andReturn();
            assertThat(session.getId()).isNotEqualTo(sessionIdBefore);

            MvcResult authStatus = mvc.perform(get("/auth/status").session(session))
                    .andExpect(jsonPath("$.authenticated").value(true))
                    .andExpect(jsonPath("$.expiresAt").isNotEmpty())
                    .andExpect(jsonPath("$.scopes[1]").value("Group.ReadWrite.All"))
                    .andReturn();

            for (MvcResult result : List.of(callback, authStatus)) {
                assertThat(result.getResponse().getContentAsString()).doesNotContain(ACCESS_TOKEN);
                assertThat(result.getResponse().getHeaderNames())
                        .allSatisfy(name -> assertThat(result.getResponse().getHeaders(name).toString())
                                .doesNotContain(ACCESS_TOKEN));
            }
            assertThat(logs.list).isNotEmpty().extracting(ILoggingEvent::getFormattedMessage)
                    .noneMatch(line -> line.contains(ACCESS_TOKEN) || line.contains(CLIENT_SECRET)
                            || line.contains(verifier));
        } finally {
            rootLogger.setLevel(originalLevel);
            rootLogger.detachAppender(logs);
        }
    }

    @Test
    void callbackWithoutStateIsRejected() throws Exception {
        startSignIn();

        assertThat(authErrorOf(mvc.perform(get("/auth/callback").session(session).param("code", "the-code"))))
                .contains("not started in this browser");
    }

    @Test
    void callbackWithWrongStateIsRejectedAndEndsThatSignIn() throws Exception {
        String state = queryOf(startSignIn()).get("state");

        for (String attempt : List.of("wrong", state)) {
            assertThat(authErrorOf(callback(attempt))).contains("not started in this browser");
        }
        expectSignedOut();
    }

    @Test
    void callbackInABrowserThatDidNotStartTheSignInIsRejected() throws Exception {
        String state = queryOf(startSignIn()).get("state");

        assertThat(authErrorOf(mvc.perform(get("/auth/callback").param("state", state).param("code", "the-code"))))
                .contains("not started in this browser");
    }

    @Test
    void declinedConsentIsReportedWithoutPersonalData(CapturedOutput output) throws Exception {
        String state = queryOf(startSignIn()).get("state");

        String message = authErrorOf(mvc.perform(get("/auth/callback").session(session).param("state", state)
                .param("error", "access_denied")
                .param("error_description", "AADSTS65004: User admin@example.com declined.\r\nTrace ID: 1")));

        assertThat(message).contains("access_denied, AADSTS65004").doesNotContain("admin@example.com");
        assertThat(output).contains("AADSTS65004: User admin@example.com declined. Trace ID: 1");
        expectSignedOut();
    }

    @Test
    void anOddErrorCodeIsNotPassedOn() throws Exception {
        String state = queryOf(startSignIn()).get("state");

        String message = authErrorOf(mvc.perform(get("/auth/callback").session(session).param("state", state)
                .param("error", "<script>&x=1\r\nSet-Cookie: a=b")));

        assertThat(message).contains("(unknown error)").doesNotContain("script").doesNotContain("Cookie");
    }

    @Test
    void callbackWithNeitherCodeNorErrorIsRejected() throws Exception {
        String state = queryOf(startSignIn()).get("state");

        assertThat(authErrorOf(mvc.perform(get("/auth/callback").session(session).param("state", state))))
                .contains("did not send a sign-in code");
    }

    @Test
    void rejectedCodeIsReportedWithoutTheClientSecret() throws Exception {
        String state = queryOf(startSignIn()).get("state");
        microsoft.expect(requestTo(TOKEN_URL)).andRespond(withStatus(HttpStatus.UNAUTHORIZED).body("""
                {"error": "invalid_client", "error_description": "AADSTS7000215: Invalid secret %s"}"""
                .formatted(CLIENT_SECRET)));

        assertThat(authErrorOf(callback(state)))
                .contains("invalid_client, AADSTS7000215")
                .doesNotContain(CLIENT_SECRET);
        expectSignedOut();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "<html>", "{}", "{\"access_token\": \"fake-access-token\"}",
            "{\"access_token\": \"\", \"expires_in\": 3600}"})
    void unusableTokenResponsesAreRejected(String body) throws Exception {
        String state = queryOf(startSignIn()).get("state");
        microsoft.expect(requestTo(TOKEN_URL)).andRespond(withSuccess(body, MediaType.APPLICATION_JSON));

        assertThat(authErrorOf(callback(state))).contains("invalid_token_response").doesNotContain(ACCESS_TOKEN);
        expectSignedOut();
    }

    @Test
    void networkFailureDuringSignInIsReported() throws Exception {
        String state = queryOf(startSignIn()).get("state");
        microsoft.expect(requestTo(TOKEN_URL)).andRespond(withException(new IOException("connection reset")));

        assertThat(authErrorOf(callback(state))).contains("Could not reach Microsoft sign-in");
    }

    @Test
    void logoutForgetsTheToken() throws Exception {
        session.setAttribute(SignedInToken.class.getName(),
                new SignedInToken(ACCESS_TOKEN, Instant.now().plusSeconds(3600), List.of()));

        mvc.perform(post("/auth/logout").session(session)).andExpect(status().isNoContent());

        assertThat(session.isInvalid()).isTrue();
    }

    @Test
    void expiredOrNearlyExpiredTokenCountsAsSignedOut() throws Exception {
        for (long secondsLeft : new long[] {-1, 30}) {
            session.setAttribute(SignedInToken.class.getName(),
                    new SignedInToken(ACCESS_TOKEN, Instant.now().plusSeconds(secondsLeft), List.of()));
            expectSignedOut();
        }
    }

    private URI startSignIn() throws Exception {
        String location = mvc.perform(get("/auth/login").session(session))
                .andExpect(status().isFound())
                .andReturn().getResponse().getRedirectedUrl();
        return URI.create(location);
    }

    private ResultActions callback(String state) throws Exception {
        return mvc.perform(get("/auth/callback").session(session).param("state", state).param("code", "the-code"));
    }

    /** Expects a redirect to the dashboard and returns the message it will show. */
    private static String authErrorOf(ResultActions response) throws Exception {
        String location = response.andExpect(status().isFound()).andReturn().getResponse().getRedirectedUrl();
        assertThat(location).startsWith("/?authError=").matches("[!-~]+"); // no spaces or line breaks
        assertThat(queryOf(URI.create(location))).containsOnlyKeys("authError");
        return UriUtils.decode(queryOf(URI.create(location)).get("authError"), StandardCharsets.UTF_8);
    }

    private void expectSignedOut() throws Exception {
        mvc.perform(get("/auth/status").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(false))
                .andExpect(jsonPath("$.expiresAt").isEmpty());
    }

    private static Map<String, String> queryOf(URI uri) {
        return UriComponentsBuilder.fromUri(uri).build().getQueryParams().toSingleValueMap();
    }
}
