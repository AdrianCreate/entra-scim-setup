package com.adrian.entrascimsetup.scim;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** The JSON shapes we answer with, as defined in RFC 7643 and RFC 7644. */
final class ScimMessages {

    private ScimMessages() {
    }

    /** @param status the HTTP status again, which SCIM wants as text */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Error(List<String> schemas, String status, String scimType, String detail) {

        static Error of(int status, String scimType, String detail) {
            return new Error(List.of("urn:ietf:params:scim:api:messages:2.0:Error"),
                    String.valueOf(status), scimType, detail);
        }
    }

    record ListResponse(List<String> schemas, int totalResults, int startIndex, int itemsPerPage,
                        @JsonProperty("Resources") List<User> resources) {

        static ListResponse of(int totalResults, int startIndex, List<User> page) {
            return new ListResponse(List.of("urn:ietf:params:scim:api:messages:2.0:ListResponse"),
                    totalResults, startIndex, page.size(), page);
        }
    }

    /** Missing values are left out, because Microsoft asks for no nulls. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record User(List<String> schemas, String id, String externalId, String userName, String displayName,
                Name name, List<Email> emails, boolean active, Meta meta) {

        static User of(ScimUser user, String location) {
            boolean hasName = user.givenName() != null || user.familyName() != null;
            return new User(List.of("urn:ietf:params:scim:schemas:core:2.0:User"),
                    user.id(), user.externalId(), user.userName(), user.displayName(),
                    hasName ? new Name(user.givenName(), user.familyName()) : null,
                    user.email() == null ? null : List.of(new Email(user.email(), "work", true)),
                    user.active(), new Meta("User", user.createdAt(), user.updatedAt(), location));
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Name(String givenName, String familyName) {
    }

    record Email(String value, String type, boolean primary) {
    }

    record Meta(String resourceType, Instant created, Instant lastModified, String location) {
    }

    /** Tells clients what this receiver can do. */
    static Map<String, Object> serviceProviderConfig(int maxResults) {
        Map<String, Boolean> unsupported = Map.of("supported", false);
        return Map.of(
                "schemas", List.of("urn:ietf:params:scim:schemas:core:2.0:ServiceProviderConfig"),
                "patch", Map.of("supported", true),
                "filter", Map.of("supported", true, "maxResults", maxResults),
                "bulk", Map.of("supported", false, "maxOperations", 0, "maxPayloadSize", 0),
                "changePassword", unsupported,
                "sort", unsupported,
                "etag", unsupported,
                "authenticationSchemes", List.of(Map.of(
                        "type", "oauthbearertoken",
                        "name", "Bearer token",
                        "description", "Secret token in the Authorization header")));
    }
}
