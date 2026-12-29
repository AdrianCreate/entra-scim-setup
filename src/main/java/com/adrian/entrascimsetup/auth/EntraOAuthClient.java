package com.adrian.entrascimsetup.auth;

import com.adrian.entrascimsetup.config.EntraProperties;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;

/** Microsoft's side of the sign-in: the page we send the admin to, and swapping the code for a token. */
@Component
class EntraOAuthClient {

    private final RestClient restClient;
    private final EntraProperties properties;
    private final JsonMapper jsonMapper;
    private final Clock clock;

    EntraOAuthClient(RestClient restClient, EntraProperties properties, JsonMapper jsonMapper, Clock clock) {
        this.restClient = restClient;
        this.properties = properties;
        this.jsonMapper = jsonMapper;
        this.clock = clock;
    }

    URI authorizeUri(PendingSignIn pending) {
        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put("client_id", properties.clientId());
        parameters.put("response_type", "code");
        parameters.put("response_mode", "query");
        parameters.put("redirect_uri", properties.redirectUri());
        parameters.put("scope", String.join(" ", properties.scopes()));
        parameters.put("state", pending.state());
        parameters.put("code_challenge", pending.codeChallenge());
        parameters.put("code_challenge_method", "S256");
        parameters.put("prompt", "select_account"); // never silently reuse another signed-in Microsoft account
        return URI.create(endpoint("authorize") + "?" + encode(parameters));
    }

    /** Not retried: Microsoft accepts each code only once. */
    SignedInToken redeemCode(String code, PendingSignIn pending) {
        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put("client_id", properties.clientId());
        parameters.put("client_secret", properties.clientSecret());
        parameters.put("grant_type", "authorization_code");
        parameters.put("code", code);
        parameters.put("redirect_uri", properties.redirectUri());
        parameters.put("code_verifier", pending.codeVerifier());
        try {
            return restClient.post()
                    .uri(endpoint("token"))
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .accept(MediaType.APPLICATION_JSON)
                    // Sent as bytes because Spring's debug log prints body objects, including the client secret.
                    .body(encode(parameters).getBytes(StandardCharsets.US_ASCII))
                    .exchange((request, response) -> readToken(
                            response.getStatusCode().is2xxSuccessful(), response.getBody().readAllBytes()));
        } catch (ResourceAccessException e) {
            throw new SignInException(HttpStatus.BAD_GATEWAY, "sign_in_unreachable",
                    "Could not reach Microsoft sign-in. Check the network and try again.");
        }
    }

    private SignedInToken readToken(boolean success, byte[] body) {
        JsonNode json = parse(body);
        String accessToken = json.path("access_token").stringValue("");
        int expiresIn = json.path("expires_in").asInt(0);
        if (success && !accessToken.isBlank() && expiresIn > 0) {
            String scopes = json.path("scope").stringValue("").strip();
            return new SignedInToken(accessToken, clock.instant().plusSeconds(expiresIn),
                    scopes.isEmpty() ? List.of() : List.of(scopes.split("\\s+")));
        }
        throw new SignInException(HttpStatus.BAD_GATEWAY,
                json.path("error").stringValue("invalid_token_response"),
                json.path("error_description").stringValue("Microsoft sign-in did not return a usable token.")
                        .replace(properties.clientSecret(), "****"));
    }

    private JsonNode parse(byte[] body) {
        try {
            return jsonMapper.readTree(body);
        } catch (JacksonException e) {
            return MissingNode.getInstance(); // the exception is dropped because it may quote the token
        }
    }

    private URI endpoint(String name) {
        return UriComponentsBuilder.fromUriString(properties.loginBaseUrl())
                .pathSegment(properties.tenantId(), "oauth2", "v2.0", name)
                .build().encode().toUri();
    }

    private static String encode(Map<String, String> parameters) {
        return parameters.entrySet().stream()
                .map(p -> p.getKey() + "=" + URLEncoder.encode(p.getValue(), StandardCharsets.UTF_8).replace("+", "%20"))
                .collect(Collectors.joining("&"));
    }
}
