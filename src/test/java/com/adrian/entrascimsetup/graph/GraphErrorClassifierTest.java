package com.adrian.entrascimsetup.graph;

import static com.adrian.entrascimsetup.graph.GraphErrorCategory.PERMANENT_AUTH;
import static com.adrian.entrascimsetup.graph.GraphErrorCategory.PERMANENT_LICENSE_OR_INPUT;
import static com.adrian.entrascimsetup.graph.GraphErrorCategory.PERMANENT_PERMISSION;
import static com.adrian.entrascimsetup.graph.GraphErrorCategory.TRANSIENT_INFRA;
import static com.adrian.entrascimsetup.graph.GraphErrorCategory.TRANSIENT_PROPAGATION;
import static org.assertj.core.api.Assertions.assertThat;

import java.net.ConnectException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import tools.jackson.databind.json.JsonMapper;

class GraphErrorClassifierTest {

    private static final Clock NOON = Clock.fixed(Instant.parse("2026-01-05T12:00:00Z"), ZoneOffset.UTC);

    private final GraphErrorClassifier classifier = new GraphErrorClassifier(new JsonMapper(), NOON);

    @ParameterizedTest(name = "{0} {1} -> {2}")
    @CsvSource({
            "429, TooManyRequests,                TRANSIENT_INFRA",
            "500, InternalServerError,            TRANSIENT_INFRA",
            "502, BadGateway,                     TRANSIENT_INFRA",
            "503, ServiceUnavailable,             TRANSIENT_INFRA",
            "504, GatewayTimeout,                 TRANSIENT_INFRA",
            "409, Directory_ConcurrencyViolation, TRANSIENT_INFRA",
            "404, Request_ResourceNotFound,       TRANSIENT_PROPAGATION",
            "404, SomeOtherNotFoundCode,          TRANSIENT_PROPAGATION",
            "401, UnknownError,                   TRANSIENT_PROPAGATION",
            "401, InvalidAuthenticationToken,     PERMANENT_AUTH",
            "401, Unauthorized,                   PERMANENT_AUTH",
            "403, Authorization_RequestDenied,    PERMANENT_PERMISSION",
            "403, AccessDenied,                   PERMANENT_PERMISSION",
            "403, Authentication_RequestFromNonPremiumTenantOrB2CTenant, PERMANENT_LICENSE_OR_INPUT",
            "400, Request_BadRequest,             PERMANENT_LICENSE_OR_INPUT",
            "402, PaymentRequired,                PERMANENT_LICENSE_OR_INPUT",
            "409, Conflict,                       PERMANENT_OTHER",
            "405, MethodNotAllowed,               PERMANENT_OTHER",
            "501, NotImplemented,                 PERMANENT_OTHER",
            "302, Redirect,                       PERMANENT_OTHER"
    })
    void classifiesByStatusAndCode(int status, String code, GraphErrorCategory expected) {
        assertThat(classify(status, graphError(code)).getCategory()).isEqualTo(expected);
    }

    @Test
    void networkErrorsAreTransientAndHaveNoStatus() {
        ConnectException cause = new ConnectException("refused");

        GraphApiException e = classifier.fromTransportError(HttpMethod.GET, "/v1.0/groups", "client-1", cause);

        assertThat(e.getCategory()).isEqualTo(TRANSIENT_INFRA);
        assertThat(e).hasCause(cause).hasMessageContaining("no response").hasMessageContaining("ConnectException");
        assertThat(e.getContext().httpStatus()).isNull();
    }

    @ParameterizedTest
    @EnumSource(GraphErrorCategory.class)
    void onlyTransientErrorsAreRetryableAndPropagationNeedsPermission(GraphErrorCategory category) {
        GraphDiagnosticContext context = classify(400, "").getContext();
        GraphApiException e = new GraphApiException(category, context, null);

        assertThat(e.isRetryable(false)).isEqualTo(category == TRANSIENT_INFRA);
        assertThat(e.isRetryable(true)).isEqualTo(category == TRANSIENT_INFRA || category == TRANSIENT_PROPAGATION);
    }

    @Test
    void collectsAllDiagnostics() {
        HttpHeaders headers = new HttpHeaders();
        headers.set("request-id", "req-1");
        headers.set("x-ms-ags-diagnostic", "{\"ServerInfo\":{\"DataCenter\":\"X\"}}");
        headers.set("Retry-After", "7");
        String body = """
                {"error": {"code": "Request_ResourceNotFound", "message": "Not there",
                           "innerError": {"date": "2026-01-05T12:00:00", "request-id": "inner-req"}}}""";

        GraphApiException e = classifier.fromResponse(HttpMethod.GET, "/v1.0/groups/1", "client-1", 404, headers, body);

        assertThat(e.getContext()).isEqualTo(new GraphDiagnosticContext(
                404, "Request_ResourceNotFound", "Not there",
                "{\"date\":\"2026-01-05T12:00:00\",\"request-id\":\"inner-req\"}",
                "req-1", "client-1", "{\"ServerInfo\":{\"DataCenter\":\"X\"}}", 7L, "/v1.0/groups/1", "GET"));
        assertThat(e).hasMessageContainingAll("GET", "/v1.0/groups/1", "404", "Request_ResourceNotFound",
                "Not there", "TRANSIENT_PROPAGATION", "req-1", "client-1");
    }

    @Test
    void takesRequestIdFromInnerErrorWhenTheHeaderIsMissing() {
        GraphApiException e = classify(500, """
                {"error": {"code": "x", "message": "y", "innererror": {"request-id": "inner-req"}}}""");

        assertThat(e.getContext().requestId()).isEqualTo("inner-req");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  "})
    void emptyBodyIsHandled(String body) {
        assertThat(classify(401, body).getCategory()).isEqualTo(TRANSIENT_PROPAGATION);
        assertThat(classify(403, body).getCategory()).isEqualTo(PERMANENT_PERMISSION);
        assertThat(classify(503, body).getCategory()).isEqualTo(TRANSIENT_INFRA);
        assertThat(classify(503, body).getContext().errorCode()).isNull();
        assertThat(classify(503, body).getContext().errorMessage()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "<html>\n  <h1>Bad gateway</h1>\n</html>",
            "{\"error\": {\"code\": \"Unfinished",
            "{\"error\": \"just text\"}",
            "{\"error\": null}",
            "[]", "null", "42"
    })
    void bodiesThatAreNotGraphErrorsKeepTheirTextAndUseTheStatus(String body) {
        GraphApiException e = classify(400, body);

        assertThat(e.getCategory()).isEqualTo(PERMANENT_LICENSE_OR_INPUT);
        assertThat(e.getContext().errorCode()).isNull();
        assertThat(e.getContext().errorMessage()).isEqualTo(body.replaceAll("\\s+", " "));
        assertThat(classify(401, body).getCategory()).isEqualTo(PERMANENT_AUTH);
    }

    @Test
    void unexpectedFieldTypesDoNotCrash() {
        GraphApiException e = classify(400, "{\"error\": {\"code\": 5, \"message\": {}, \"innerError\": \"text\"}}");

        assertThat(e.getContext().errorCode()).isNull();
        assertThat(e.getContext().errorMessage()).isNull();
        assertThat(e.getContext().innerError()).isEqualTo("\"text\"");
    }

    @Test
    void longNonJsonBodiesAreShortened() {
        assertThat(classify(502, "x".repeat(5000)).getContext().errorMessage()).hasSize(203).endsWith("...");
    }

    @ParameterizedTest(name = "Retry-After \"{0}\" -> {1}")
    @CsvSource(delimiter = '|', value = {
            "120                           | 120",
            "0                             | 0",
            "Mon, 05 Jan 2026 12:00:30 GMT | 30",
            "Mon, 05 Jan 2026 11:00:00 GMT | 0",
            "-5                            |",
            "soon                          |",
            "99999999999999999999          |",
            "''                            |"
    })
    void parsesRetryAfter(String header, Long expected) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("Retry-After", header);

        GraphApiException e = classifier.fromResponse(HttpMethod.GET, "/x", "client-1", 429, headers, "");

        assertThat(e.getContext().retryAfterSeconds()).isEqualTo(expected);
    }

    @Test
    void retryAfterDateIsRoundedUp() {
        Clock halfPast = Clock.fixed(Instant.parse("2026-01-05T12:00:00.500Z"), ZoneOffset.UTC);
        HttpHeaders headers = new HttpHeaders();
        headers.set("Retry-After", "Mon, 05 Jan 2026 12:00:02 GMT");

        GraphApiException e = new GraphErrorClassifier(new JsonMapper(), halfPast)
                .fromResponse(HttpMethod.GET, "/x", "client-1", 429, headers, "");

        assertThat(e.getContext().retryAfterSeconds()).isEqualTo(2);
    }

    private GraphApiException classify(int status, String body) {
        return classifier.fromResponse(HttpMethod.GET, "/v1.0/test", "client-1", status, new HttpHeaders(), body);
    }

    private static String graphError(String code) {
        return "{\"error\": {\"code\": \"" + code + "\", \"message\": \"some message\"}}";
    }
}
