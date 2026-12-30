package com.adrian.entrascimsetup.scim;

import com.adrian.entrascimsetup.config.ScimProperties;
import com.adrian.entrascimsetup.scim.ScimEvent.Operation;
import com.adrian.entrascimsetup.scim.ScimStore.Update;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import tools.jackson.databind.JsonNode;

/**
 * The SCIM 2.0 receiver: Microsoft Entra calls this to create, change and remove users. Only the parts
 * Entra needs for users are implemented; groups are not. {@link ScimRequestGuard} checks the token.
 */
@RestController
@RequestMapping(ScimController.PATH)
class ScimController {

    static final String PATH = "/scim/v2";
    static final MediaType SCIM_JSON = MediaType.valueOf("application/scim+json");

    private static final Logger log = LoggerFactory.getLogger(ScimController.class);
    private static final int MAX_PAGE_SIZE = 200;

    /** For example: userName eq "adrian@example.com". A quote inside the text is written as \". */
    private static final Pattern FILTER = Pattern.compile(
            "\\s*(userName|externalId)\\s+eq\\s+\"((?:[^\"\\\\]|\\\\.)*)\"\\s*", Pattern.CASE_INSENSITIVE);

    private final ScimStore store;
    private final ScimProperties properties;
    private final Clock clock;

    ScimController(ScimStore store, ScimProperties properties, Clock clock) {
        this.store = store;
        this.properties = properties;
        this.clock = clock;
    }

    /** Finding nobody is a normal answer (200 with an empty list), not a 404. */
    @GetMapping("/Users")
    ResponseEntity<?> search(@RequestParam(required = false) String filter,
                             @RequestParam(defaultValue = "1") int startIndex,
                             @RequestParam(defaultValue = "" + MAX_PAGE_SIZE) int count,
                             HttpServletRequest request) {
        List<ScimUser> found = store.all();
        String searchedName = null;
        if (filter != null) {
            Matcher matcher = FILTER.matcher(filter);
            if (!matcher.matches()) {
                throw ScimException.badRequest("invalidFilter",
                        "Supported filters: userName eq \"...\" and externalId eq \"...\"");
            }
            String value = matcher.group(2).replaceAll("\\\\(.)", "$1");
            boolean byUserName = matcher.group(1).equalsIgnoreCase("userName");
            Predicate<ScimUser> matches = byUserName
                    ? user -> value.equalsIgnoreCase(user.userName())
                    : user -> value.equals(user.externalId());
            found = found.stream().filter(matches).toList();
            searchedName = byUserName ? value : null;
        }
        if (filter != null && found.size() == 1) {
            ScimRequestGuard.describe(request, Operation.READ, found.getFirst());
        } else {
            ScimRequestGuard.describeSearch(request,
                    found.isEmpty() ? Operation.PROBE : Operation.READ, searchedName);
        }

        int first = Math.max(startIndex, 1); // SCIM counts from 1
        List<ScimMessages.User> page = found.stream()
                .skip(first - 1L)
                .limit(Math.clamp(count, 0, MAX_PAGE_SIZE))
                .map(this::toMessage)
                .toList();
        return answer(HttpStatus.OK).body(ScimMessages.ListResponse.of(found.size(), first, page));
    }

    @GetMapping("/Users/{id}")
    ResponseEntity<?> get(@PathVariable String id, HttpServletRequest request) {
        ScimUser user = store.find(id).orElseThrow(() -> ScimException.userNotFound(id));
        ScimRequestGuard.describe(request, Operation.READ, user);
        return answer(HttpStatus.OK).body(toMessage(user));
    }

    @PostMapping("/Users")
    ResponseEntity<?> create(@RequestBody JsonNode body, HttpServletRequest request) {
        Instant now = clock.instant();
        ScimUser user = new ScimUserEditor(true).setAll(body).toUser(UUID.randomUUID().toString(), now, now);
        // The ID is only known to the event log if the user is really stored.
        ScimRequestGuard.describeSearch(request, Operation.CREATE, user.userName());
        store.create(user);
        ScimRequestGuard.describe(request, Operation.CREATE, user);
        return answer(HttpStatus.CREATED).location(URI.create(locationOf(user))).body(toMessage(user));
    }

    @PatchMapping("/Users/{id}")
    ResponseEntity<?> patch(@PathVariable String id, @RequestBody JsonNode body, HttpServletRequest request) {
        return updated(request, store.update(id, user ->
                new ScimUserEditor(user).patch(body).toUser(id, user.createdAt(), clock.instant())));
    }

    /** Replaces everything. Only "active" is kept if missing, so nobody gets access back by accident. */
    @PutMapping("/Users/{id}")
    ResponseEntity<?> replace(@PathVariable String id, @RequestBody JsonNode body, HttpServletRequest request) {
        return updated(request, store.update(id, user ->
                new ScimUserEditor(user.active()).setAll(body).toUser(id, user.createdAt(), clock.instant())));
    }

    @DeleteMapping("/Users/{id}")
    ResponseEntity<?> delete(@PathVariable String id, HttpServletRequest request) {
        ScimRequestGuard.describe(request, Operation.DELETE, store.delete(id));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/ServiceProviderConfig")
    ResponseEntity<?> serviceProviderConfig() {
        return answer(HttpStatus.OK).body(ScimMessages.serviceProviderConfig(MAX_PAGE_SIZE));
    }

    /** Anything else, for example /Groups, also gets a proper SCIM error and shows up in the event log. */
    @RequestMapping("/**")
    ResponseEntity<?> unsupported(HttpServletRequest request) {
        throw new ScimException(HttpStatus.NOT_FOUND, null,
                request.getMethod() + " is not supported for this address");
    }

    @ExceptionHandler
    ResponseEntity<?> handle(Exception e) {
        return switch (e) {
            case ScimException refused -> error(refused.getStatus(), refused.getScimType(), refused.getMessage());
            case HttpMessageNotReadableException _ ->
                    error(HttpStatus.BAD_REQUEST, "invalidSyntax", "The request body is not valid JSON");
            case MethodArgumentTypeMismatchException mismatch ->
                    error(HttpStatus.BAD_REQUEST, "invalidValue", "Invalid value for " + mismatch.getName());
            case ErrorResponse known -> error(known.getStatusCode(), null, known.getBody().getDetail());
            default -> {
                log.error("Unexpected error in the SCIM receiver", e);
                yield error(HttpStatus.INTERNAL_SERVER_ERROR, null, "Unexpected error");
            }
        };
    }

    private ResponseEntity<?> updated(HttpServletRequest request, Update update) {
        boolean deactivated = update.before().active() && !update.after().active();
        ScimRequestGuard.describe(request, deactivated ? Operation.DEACTIVATE : Operation.UPDATE, update.after());
        return answer(HttpStatus.OK).body(toMessage(update.after()));
    }

    private static ResponseEntity<?> error(HttpStatusCode status, String scimType, String detail) {
        ResponseEntity.BodyBuilder response = answer(status);
        if (status.value() == HttpStatus.UNAUTHORIZED.value()) {
            response.header(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        }
        return response.body(ScimMessages.Error.of(status.value(), scimType, detail));
    }

    private static ResponseEntity.BodyBuilder answer(HttpStatusCode status) {
        return ResponseEntity.status(status).contentType(SCIM_JSON);
    }

    private ScimMessages.User toMessage(ScimUser user) {
        return ScimMessages.User.of(user, locationOf(user));
    }

    private String locationOf(ScimUser user) {
        return properties.endpointUrl() + "/Users/" + user.id();
    }
}
