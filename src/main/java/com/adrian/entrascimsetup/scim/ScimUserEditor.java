package com.adrian.entrascimsetup.scim;

import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/**
 * Turns SCIM JSON into changes to a user. Create, replace and patch all end up in {@link #set}, so
 * they accept the same attributes and the same spellings.
 *
 * <p>Attributes we do not store, such as department, are ignored rather than refused: Entra sends
 * several of them by default, and refusing would make it give up on the whole user.
 */
class ScimUserEditor {

    private static final Logger log = LoggerFactory.getLogger(ScimUserEditor.class);
    private static final String CORE_SCHEMA_PREFIX = "urn:ietf:params:scim:schemas:core:2.0:user:";

    private String externalId;
    private String userName;
    private String displayName;
    private String givenName;
    private String familyName;
    private String email;
    private boolean active;

    /** Starts with an empty user. */
    ScimUserEditor(boolean active) {
        this.active = active;
    }

    /** Starts with an existing user. */
    ScimUserEditor(ScimUser user) {
        externalId = user.externalId();
        userName = user.userName();
        displayName = user.displayName();
        givenName = user.givenName();
        familyName = user.familyName();
        email = user.email();
        active = user.active();
    }

    ScimUser toUser(String id, Instant createdAt, Instant updatedAt) {
        if (userName == null || userName.isBlank()) {
            throw ScimException.badRequest("invalidValue", "userName is required");
        }
        return new ScimUser(id, externalId, userName, displayName, givenName, familyName, email, active,
                createdAt, updatedAt);
    }

    /** Applies a whole user, or the value of a patch operation without a path. */
    ScimUserEditor setAll(JsonNode attributes) {
        if (attributes == null || !attributes.isObject()) {
            throw ScimException.badRequest("invalidSyntax", "Expected a JSON object with user attributes");
        }
        for (Map.Entry<String, JsonNode> attribute : attributes.properties()) {
            set(attribute.getKey(), attribute.getValue());
        }
        return this;
    }

    /** Applies a PatchOp message. Entra writes "Replace", the standard says "replace"; both are fine. */
    ScimUserEditor patch(JsonNode body) {
        JsonNode operations = body.get("Operations");
        if (operations == null || !operations.isArray()) {
            throw ScimException.badRequest("invalidSyntax", "A PATCH request needs a list of Operations");
        }
        for (JsonNode operation : operations) {
            String op = operation.path("op").asString("").toLowerCase(Locale.ROOT);
            String path = operation.path("path").asString("");
            switch (op) {
                case "add", "replace" -> {
                    if (path.isBlank()) {
                        setAll(operation.get("value"));
                    } else {
                        set(path, operation.get("value"));
                    }
                }
                case "remove" -> {
                    if (path.isBlank()) {
                        throw ScimException.badRequest("noTarget", "A remove operation needs a path");
                    }
                    set(path, null);
                }
                default -> throw ScimException.badRequest("invalidSyntax", "Unknown patch operation '" + op + "'");
            }
        }
        return this;
    }

    /** @param value null removes the attribute */
    private void set(String path, JsonNode value) {
        String name = path.strip().toLowerCase(Locale.ROOT);
        if (name.startsWith(CORE_SCHEMA_PREFIX)) {
            name = name.substring(CORE_SCHEMA_PREFIX.length());
        }
        switch (name) {
            case "username" -> userName = text(path, value);
            case "externalid" -> externalId = text(path, value);
            case "displayname" -> displayName = text(path, value);
            case "active" -> active = bool(path, value);
            case "name.givenname" -> givenName = text(path, value);
            case "name.familyname" -> familyName = text(path, value);
            case "name" -> setName(value);
            case "emails" -> email = text(path, pickEmail(value));
            case "emails[type eq \"work\"]", "emails[type eq \"work\"].value" -> email = text(path, value);
            default -> log.debug("Ignoring SCIM attribute that we do not store: {}", name);
        }
    }

    private void setName(JsonNode value) {
        if (isNull(value)) {
            givenName = null;
            familyName = null;
            return;
        }
        for (Map.Entry<String, JsonNode> part : value.properties()) {
            set("name." + part.getKey(), part.getValue());
        }
    }

    /** We store one address: the work one, otherwise the primary one, otherwise the first. */
    private static JsonNode pickEmail(JsonNode emails) {
        if (isNull(emails) || !emails.isArray()) {
            return emails;
        }
        JsonNode primary = null;
        for (JsonNode candidate : emails) {
            if ("work".equalsIgnoreCase(candidate.path("type").asString(""))) {
                return candidate;
            }
            if (primary == null && candidate.path("primary").asBoolean(false)) {
                primary = candidate;
            }
        }
        return primary != null ? primary : emails.get(0);
    }

    private static String text(String path, JsonNode value) {
        JsonNode simple = unwrap(value);
        if (isNull(simple)) {
            return null;
        }
        if (!simple.isValueNode()) {
            throw ScimException.badRequest("invalidValue", "Expected a text value for " + path);
        }
        return simple.asString();
    }

    /** Entra may send "False" as text instead of the JSON value false. */
    private static boolean bool(String path, JsonNode value) {
        String text = text(path, value);
        if ("true".equalsIgnoreCase(text)) {
            return true;
        }
        if ("false".equalsIgnoreCase(text)) {
            return false;
        }
        // Never guess here: a wrong guess would give someone access or take it away.
        throw ScimException.badRequest("invalidValue", path + " must be true or false");
    }

    /** Some clients wrap a simple value, as in [{"value": "x"}]. */
    private static JsonNode unwrap(JsonNode value) {
        JsonNode result = value;
        if (result != null && result.isArray() && result.size() == 1) {
            result = result.get(0);
        }
        return result != null && result.has("value") ? result.get("value") : result;
    }

    private static boolean isNull(JsonNode value) {
        return value == null || value.isNull();
    }
}
