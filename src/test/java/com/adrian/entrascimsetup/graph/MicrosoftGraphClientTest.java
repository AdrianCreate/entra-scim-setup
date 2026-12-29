package com.adrian.entrascimsetup.graph;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withNoContent;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import com.adrian.entrascimsetup.config.GraphProperties;
import java.net.SocketTimeoutException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

class MicrosoftGraphClientTest {

    private static final String BASE = "https://graph.invalid/v1.0";
    private static final String TOKEN = "fake-access-token";
    private static final String SCIM_SECRET = "fake-scim-secret";

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final MicrosoftGraphClient client = clientWithToken(TOKEN);

    private final Logger rootLogger = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    private final Level originalLevel = rootLogger.getLevel();
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    record Group(String id, String displayName) {
    }

    /** Captures everything down to TRACE, so secrets leaked by Spring's own logging are caught too. */
    @BeforeEach
    void captureLogs() {
        logs.start();
        rootLogger.addAppender(logs);
        rootLogger.setLevel(Level.TRACE);
    }

    @AfterEach
    void restoreLogs() {
        rootLogger.setLevel(originalLevel);
        rootLogger.detachAppender(logs);
    }

    @Test
    void getSendsHeadersAndReadsJson() {
        server.expect(requestTo(BASE + "/groups/42"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer " + TOKEN))
                .andExpect(header("Accept", "application/json"))
                .andRespond(withSuccess("""
                        {"id": "42", "displayName": "adrian-scim-group", "somethingNew": true}""",
                        MediaType.APPLICATION_JSON));

        assertThat(client.get("/groups/{id}", Group.class, 42)).isEqualTo(new Group("42", "adrian-scim-group"));
        server.verify();
    }

    @Test
    void sendsANewClientRequestIdEveryTime() {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            server.expect(requestTo(BASE + "/groups"))
                    .andExpect(request -> ids.add(request.getHeaders().getFirst("client-request-id")))
                    .andRespond(withNoContent());
        }

        client.get("/groups", Group.class);
        client.get("/groups", Group.class);

        assertThat(ids).hasSize(2).doesNotHaveDuplicates().allSatisfy(id -> assertThat(UUID.fromString(id)).isNotNull());
    }

    @Test
    void encodesValuesInQueries() {
        server.expect(requestTo(BASE + "/groups?$filter=displayName%20eq%20'adrian-a%26b'"))
                .andRespond(withNoContent());

        client.get("/groups?$filter=displayName eq '{name}'", Group.class, "adrian-a&b");

        server.verify();
    }

    @Test
    void postSendsJsonAndReadsTheCreatedObject() {
        server.expect(requestTo(BASE + "/groups"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(content().json("{\"displayName\": \"adrian-scim-group\"}"))
                .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"id\": \"42\", \"displayName\": \"adrian-scim-group\"}"));

        Group created = client.post("/groups", Map.of("displayName", "adrian-scim-group"), Group.class);

        assertThat(created.id()).isEqualTo("42");
    }

    @Test
    void writesWithoutAResponseBodyWork() {
        server.expect(requestTo(BASE + "/a/1")).andExpect(method(HttpMethod.PUT))
                .andExpect(content().json("{\"x\": 1}")).andRespond(withNoContent());
        server.expect(requestTo(BASE + "/a/1")).andExpect(method(HttpMethod.PATCH))
                .andExpect(content().json("{\"x\": 2}")).andRespond(withNoContent());
        server.expect(requestTo(BASE + "/a/1")).andExpect(method(HttpMethod.DELETE)).andRespond(withNoContent());
        server.expect(requestTo(BASE + "/a/1/start")).andExpect(method(HttpMethod.POST))
                .andExpect(content().string("")).andRespond(withNoContent());

        client.put("/a/{id}", Map.of("x", 1), 1);
        client.patch("/a/{id}", Map.of("x", 2), 1);
        client.delete("/a/{id}", 1);
        assertThat(client.post("/a/{id}/start", null, Void.class, 1)).isNull();

        server.verify();
    }

    @Test
    void errorResponseBecomesGraphApiExceptionWithDiagnostics() {
        List<String> sentId = new ArrayList<>();
        server.expect(requestTo(BASE + "/groups?$top=1"))
                .andExpect(request -> sentId.add(request.getHeaders().getFirst("client-request-id")))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
                        .header("request-id", "req-1")
                        .header("Retry-After", "17")
                        .body("{\"error\": {\"code\": \"TooManyRequests\", \"message\": \"Slow down\"}}"));

        GraphApiException e = failureOf(() -> client.get("/groups?$top=1", Group.class));

        assertThat(e.getCategory()).isEqualTo(GraphErrorCategory.TRANSIENT_INFRA);
        assertThat(e.getContext()).isEqualTo(new GraphDiagnosticContext(429, "TooManyRequests", "Slow down",
                null, "req-1", sentId.getFirst(), null, 17L, "/v1.0/groups", "GET"));
        assertThat(allLogs()).contains("Graph request failed", "TRANSIENT_INFRA", "req-1", sentId.getFirst());
    }

    @Test
    void networkFailureBecomesTransientInfra() {
        server.expect(requestTo(BASE + "/groups")).andRespond(withException(new SocketTimeoutException("timed out")));

        GraphApiException e = failureOf(() -> client.get("/groups", Group.class));

        assertThat(e.getCategory()).isEqualTo(GraphErrorCategory.TRANSIENT_INFRA);
        assertThat(e).hasCauseInstanceOf(SocketTimeoutException.class);
        assertThat(e.getContext().clientRequestId()).isNotBlank();
    }

    @Test
    void successWithUnreadableBodyIsNotRetryable() {
        server.expect(requestTo(BASE + "/groups"))
                .andRespond(withSuccess("<html>", MediaType.TEXT_HTML).header("request-id", "req-1"));

        GraphApiException e = failureOf(() -> client.post("/groups", Map.of(), Group.class));

        assertThat(e.getCategory()).isEqualTo(GraphErrorCategory.PERMANENT_OTHER);
        assertThat(e.getContext().httpStatus()).isEqualTo(200);
        assertThat(e.getContext().requestId()).isEqualTo("req-1");
    }

    @Test
    void secretsNeverReachExceptionsOrLogsEvenIfGraphRepeatsThem() {
        server.expect(requestTo(BASE + "/servicePrincipals/1/synchronization/secrets"))
                .andExpect(content().string(containsString(SCIM_SECRET)))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).body("""
                        {"error": {"code": "Bad", "message": "Rejected %s for Bearer %s",
                                   "innerError": {"value": "%s"}}}""".formatted(SCIM_SECRET, TOKEN, SCIM_SECRET)));
        Map<String, Object> body = Map.of("value", List.of(
                Map.of("key", "BaseAddress", "value", "https://scim.invalid"),
                Map.of("key", "SecretToken", "value", SCIM_SECRET)));

        GraphApiException e = failureOf(() -> client.put("/servicePrincipals/{id}/synchronization/secrets", body, 1));

        assertThat(e.getMessage()).contains("Rejected **** for Bearer ****");
        assertThat(e.getMessage() + e.getContext() + allLogs()).doesNotContain(TOKEN, SCIM_SECRET);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "fake token", "fake-token\n", "fake-t\u00f6ken"})
    void unusableTokensAreRefusedWithoutPrintingThem(String token) {
        assertThatIllegalStateException()
                .isThrownBy(() -> clientWithToken(token).get("/groups", Group.class))
                .withMessage("Graph access token is missing or contains invalid characters");
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://evil.invalid/groups", "//evil.invalid/groups", "groups", ""})
    void onlyAcceptsPathsRelativeToTheGraphBaseUrl(String path) {
        assertThatIllegalArgumentException().isThrownBy(() -> client.get(path, Group.class));
    }

    private MicrosoftGraphClient clientWithToken(String token) {
        JsonMapper jsonMapper = new JsonMapper();
        return new MicrosoftGraphClient(builder.build(), new GraphProperties(BASE), () -> token,
                new GraphErrorClassifier(jsonMapper, Clock.systemUTC()), jsonMapper);
    }

    private GraphApiException failureOf(ThrowingCallable call) {
        GraphApiException e = catchThrowableOfType(GraphApiException.class, call);
        assertThat(e).isNotNull();
        return e;
    }

    private String allLogs() {
        return logs.list.stream()
                .map(event -> event.getFormattedMessage() + ThrowableProxyUtil.asString(event.getThrowableProxy()))
                .collect(Collectors.joining("\n"));
    }
}
