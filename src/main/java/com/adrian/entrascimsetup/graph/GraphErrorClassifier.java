package com.adrian.entrascimsetup.graph;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;

/** Turns a failed Graph call into a {@link GraphApiException} with a category and diagnostics. */
@Component
public class GraphErrorClassifier {

    private static final int MAX_RAW_BODY_LENGTH = 200;

    private final JsonMapper jsonMapper;
    private final Clock clock;

    public GraphErrorClassifier(JsonMapper jsonMapper, Clock clock) {
        this.jsonMapper = jsonMapper;
        this.clock = clock;
    }

    /** For calls where Graph answered with an error status. */
    public GraphApiException fromResponse(HttpMethod method, String path, String clientRequestId,
                                          int status, HttpHeaders headers, String body) {
        JsonNode error = parse(body).path("error");
        JsonNode innerError = error.has("innerError") ? error.path("innerError") : error.path("innererror");
        String code = error.path("code").stringValue(null);
        String message = error.isObject() ? error.path("message").stringValue(null) : shorten(body);
        if (message != null && message.isBlank()) { // seen live with 401 UnknownError
            message = "Microsoft gave no explanation.";
        }
        String requestId = headers.getFirst("request-id");

        GraphDiagnosticContext context = new GraphDiagnosticContext(
                status,
                code,
                message,
                innerError.isMissingNode() ? null : innerError.toString(),
                requestId != null ? requestId : innerError.path("request-id").stringValue(null),
                clientRequestId,
                headers.getFirst("x-ms-ags-diagnostic"),
                parseRetryAfter(headers.getFirst(HttpHeaders.RETRY_AFTER)),
                path,
                method.name());
        return new GraphApiException(categorize(status, code, body), context, null);
    }

    /** For calls that got no usable answer: connection failures and timeouts. */
    public GraphApiException fromTransportError(HttpMethod method, String path, String clientRequestId,
                                                Throwable cause) {
        return new GraphApiException(GraphErrorCategory.TRANSIENT_INFRA,
                withoutGraphError(method, path, clientRequestId, null, null,
                        "Network error or timeout: " + cause.getClass().getSimpleName()),
                cause);
    }

    /** For calls that succeeded but whose body we could not read. Not retryable: the change was made. */
    public GraphApiException fromUnreadableSuccess(HttpMethod method, String path, String clientRequestId,
                                                   int status, HttpHeaders headers, Throwable cause) {
        return new GraphApiException(GraphErrorCategory.PERMANENT_OTHER,
                withoutGraphError(method, path, clientRequestId, status, headers.getFirst("request-id"),
                        "The call succeeded but its response body could not be read"),
                cause);
    }

    private static GraphErrorCategory categorize(int status, String code, String body) {
        if (status == 429 || (status >= 500 && status != 501)) { // 501 = not implemented, waiting won't help
            return GraphErrorCategory.TRANSIENT_INFRA;
        }
        return switch (status) {
            case 400, 402, 422 -> GraphErrorCategory.PERMANENT_LICENSE_OR_INPUT;
            // No usable reason given: seen right after creating an object. Any named reason is a real rejection.
            case 401 -> "UnknownError".equals(code) || isBlank(body)
                    ? GraphErrorCategory.TRANSIENT_PROPAGATION
                    : GraphErrorCategory.PERMANENT_AUTH;
            case 403 -> isLicenseCode(code)
                    ? GraphErrorCategory.PERMANENT_LICENSE_OR_INPUT
                    : GraphErrorCategory.PERMANENT_PERMISSION;
            // Every 404, whatever its code: not all Graph services use Request_ResourceNotFound.
            case 404 -> GraphErrorCategory.TRANSIENT_PROPAGATION;
            case 409 -> "Directory_ConcurrencyViolation".equals(code)
                    ? GraphErrorCategory.TRANSIENT_INFRA
                    : GraphErrorCategory.PERMANENT_OTHER;
            default -> GraphErrorCategory.PERMANENT_OTHER;
        };
    }

    /** Some license problems arrive as 403; telling the admin to fix permissions would mislead them. */
    private static boolean isLicenseCode(String code) {
        String lower = code == null ? "" : code.toLowerCase(Locale.ROOT);
        return lower.contains("license") || lower.contains("premium");
    }

    /** Accepts both allowed formats: a number of seconds or an HTTP date. Null if absent or invalid. */
    private Long parseRetryAfter(String value) {
        if (isBlank(value)) {
            return null;
        }
        String trimmed = value.strip();
        try {
            if (trimmed.matches("\\d+")) {
                return Long.valueOf(trimmed);
            }
            Instant retryAt = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            long millis = Duration.between(clock.instant(), retryAt).toMillis();
            return Math.max(0, Math.ceilDiv(millis, 1000L)); // round up so we never retry too early
        } catch (NumberFormatException | DateTimeException e) {
            return null;
        }
    }

    private JsonNode parse(String body) {
        if (isBlank(body)) {
            return MissingNode.getInstance();
        }
        try {
            return jsonMapper.readTree(body);
        } catch (JacksonException e) {
            return MissingNode.getInstance(); // e.g. an HTML page from a proxy
        }
    }

    private static String shorten(String body) {
        if (isBlank(body)) {
            return null;
        }
        String oneLine = body.strip().replaceAll("\\s+", " ");
        return oneLine.length() <= MAX_RAW_BODY_LENGTH ? oneLine : oneLine.substring(0, MAX_RAW_BODY_LENGTH) + "...";
    }

    private static GraphDiagnosticContext withoutGraphError(HttpMethod method, String path, String clientRequestId,
                                                            Integer status, String requestId, String message) {
        return new GraphDiagnosticContext(
                status, null, message, null, requestId, clientRequestId, null, null, path, method.name());
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
