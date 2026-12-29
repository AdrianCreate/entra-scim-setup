package com.adrian.entrascimsetup.graph;

import com.adrian.entrascimsetup.config.GraphProperties;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.DefaultUriBuilderFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends single requests to Microsoft Graph. Every failure becomes a {@link GraphApiException}.
 * It does not retry.
 *
 * <p>It only sees paths and ids, so it cannot check names: callers must call
 * {@link com.adrian.entrascimsetup.safety.ResourceNamingGuard#requireAllowed} before every write or delete.
 *
 * <p>Paths start with "/" and are relative to the Graph base URL. Pass ids and other values as
 * {@code {placeholders}} so they are encoded: {@code get("/groups/{id}", Group.class, id)}.
 */
@Component
public class MicrosoftGraphClient {

    private static final Logger log = LoggerFactory.getLogger(MicrosoftGraphClient.class);

    private final RestClient restClient;
    private final DefaultUriBuilderFactory uris;
    private final GraphTokenProvider tokenProvider;
    private final GraphErrorClassifier errorClassifier;
    private final JsonMapper jsonMapper;

    public MicrosoftGraphClient(RestClient graphRestClient, GraphProperties properties,
                                GraphTokenProvider tokenProvider, GraphErrorClassifier errorClassifier,
                                JsonMapper jsonMapper) {
        this.restClient = graphRestClient;
        this.uris = new DefaultUriBuilderFactory(properties.baseUrl());
        this.tokenProvider = tokenProvider;
        this.errorClassifier = errorClassifier;
        this.jsonMapper = jsonMapper;
    }

    public <T> T get(String path, Class<T> responseType, Object... uriVariables) {
        return send(HttpMethod.GET, path, null, responseType, uriVariables);
    }

    /**
     * @param body         may be null for actions that take no body
     * @param responseType use {@code Void.class} to ignore the response
     * @return null if Graph sent no body
     */
    public <T> T post(String path, Object body, Class<T> responseType, Object... uriVariables) {
        return send(HttpMethod.POST, path, body, responseType, uriVariables);
    }

    public void put(String path, Object body, Object... uriVariables) {
        send(HttpMethod.PUT, path, body, Void.class, uriVariables);
    }

    public void patch(String path, Object body, Object... uriVariables) {
        send(HttpMethod.PATCH, path, body, Void.class, uriVariables);
    }

    public void delete(String path, Object... uriVariables) {
        send(HttpMethod.DELETE, path, null, Void.class, uriVariables);
    }

    private <T> T send(HttpMethod method, String path, Object body, Class<T> responseType, Object... uriVariables) {
        URI uri = resolve(path, uriVariables);
        String endpointPath = uri.getPath();
        String token = requireUsableToken(tokenProvider.getAccessToken());
        String clientRequestId = UUID.randomUUID().toString();
        JsonNode json = body == null ? null : jsonMapper.valueToTree(body);

        RestClient.RequestBodySpec request = restClient.method(method)
                .uri(uri)
                .headers(headers -> headers.setBearerAuth(token))
                .accept(MediaType.APPLICATION_JSON)
                .header("client-request-id", clientRequestId);
        if (json != null) {
            // Sent as bytes because Spring's debug log prints body objects, including the SCIM token.
            request.contentType(MediaType.APPLICATION_JSON).body(jsonMapper.writeValueAsBytes(json));
        }

        try {
            return request.exchange((sent, response) -> {
                String responseBody = new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8);
                if (!response.getStatusCode().is2xxSuccessful()) {
                    throw errorClassifier.fromResponse(method, endpointPath, clientRequestId,
                            response.getStatusCode().value(), response.getHeaders(),
                            mask(responseBody, secretsIn(token, json)));
                }
                return read(responseBody, responseType, method, endpointPath, clientRequestId, response);
            });
        } catch (GraphApiException e) {
            throw logged(e);
        } catch (ResourceAccessException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw logged(errorClassifier.fromTransportError(method, endpointPath, clientRequestId, cause));
        }
    }

    private URI resolve(String path, Object... uriVariables) {
        // A full URL here would send the access token to whatever host it names.
        if (!path.startsWith("/") || path.startsWith("//")) {
            throw new IllegalArgumentException("Graph path must start with a single '/'");
        }
        return uris.expand(path, uriVariables);
    }

    /** Checked here because the JDK HTTP client prints an invalid header value in its exception. */
    private static String requireUsableToken(String token) {
        if (token == null || token.isEmpty() || !token.chars().allMatch(c -> c > ' ' && c <= '~')) {
            throw new IllegalStateException("Graph access token is missing or contains invalid characters");
        }
        return token;
    }

    private <T> T read(String body, Class<T> responseType, HttpMethod method, String endpointPath,
                       String clientRequestId, ClientHttpResponse response) throws IOException {
        if (responseType == Void.class || body.isBlank()) {
            return null;
        }
        try {
            return jsonMapper.readValue(body, responseType);
        } catch (JacksonException e) {
            throw errorClassifier.fromUnreadableSuccess(method, endpointPath, clientRequestId,
                    response.getStatusCode().value(), response.getHeaders(), e);
        }
    }

    /** The secret values we sent: the access token and any {@code {"key": "SecretToken", "value": ...}}. */
    private static List<String> secretsIn(String token, JsonNode requestJson) {
        List<String> secrets = new ArrayList<>();
        secrets.add(token);
        if (requestJson != null) {
            for (JsonNode entry : requestJson.findParents("key")) {
                if ("SecretToken".equalsIgnoreCase(entry.path("key").stringValue(""))) {
                    secrets.add(entry.path("value").stringValue(""));
                }
            }
        }
        return secrets;
    }

    /** Graph can repeat our input in its error text, so remove secrets before anything is stored or logged. */
    private static String mask(String text, List<String> secrets) {
        String masked = text;
        for (String secret : secrets) {
            if (!secret.isEmpty()) {
                masked = masked.replace(secret, "****");
            }
        }
        return masked;
    }

    private static GraphApiException logged(GraphApiException e) {
        log.warn("Graph request failed: category={} {}", e.getCategory(), e.getContext());
        return e;
    }
}
