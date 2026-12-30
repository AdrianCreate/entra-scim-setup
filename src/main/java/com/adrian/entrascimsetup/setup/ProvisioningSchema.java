package com.adrian.entrascimsetup.setup;

import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Prepares a provisioning job's schema so that Entra sends users, but no groups. The schema is very
 * large and must be sent back whole, so we edit the original JSON and leave everything else as it was.
 *
 * <p>A schema has rules, and each rule has object mappings such as "User to User". The on/off switch
 * is on the mapping, not on the rule.
 */
final class ProvisioningSchema {

    private static final String SCIM_CORE = "urn:ietf:params:scim:schemas:core:2.0:";

    private ProvisioningSchema() {
    }

    /**
     * @param userRuleId           the rule that sends users; needed for provisioning on demand
     * @param mappedUserAttributes the user attributes Entra will send
     */
    record Prepared(String userRuleId, List<String> mappedUserAttributes,
                    boolean userSyncEnabled, boolean groupSyncDisabled) {

        boolean isChanged() {
            return userSyncEnabled || groupSyncDisabled;
        }
    }

    /** Changes the given schema directly. */
    static Prepared sendOnlyUsers(JsonNode schema) {
        String userRuleId = null;
        List<String> attributes = List.of();
        boolean userSyncEnabled = false;
        boolean groupSyncDisabled = false;

        for (JsonNode rule : schema.path("synchronizationRules")) {
            for (JsonNode mapping : rule.path("objectMappings")) {
                if (isFor("Group", mapping) && mapping.path("enabled").asBoolean(true)) {
                    ((ObjectNode) mapping).put("enabled", false);
                    groupSyncDisabled = true;
                } else if (isFor("User", mapping) && userRuleId == null) {
                    userRuleId = rule.path("id").asString("");
                    attributes = targetAttributes(mapping);
                    if (!mapping.path("enabled").asBoolean(false)) {
                        ((ObjectNode) mapping).put("enabled", true);
                        userSyncEnabled = true;
                    }
                }
            }
        }
        if (userRuleId == null || userRuleId.isBlank()) {
            throw new SetupStepException(HttpStatus.BAD_GATEWAY, "no_user_rule",
                    "The provisioning job has no rule for users, so Entra could not send any.", null);
        }
        return new Prepared(userRuleId, attributes, userSyncEnabled, groupSyncDisabled);
    }

    private static boolean isFor(String type, JsonNode mapping) {
        return type.equalsIgnoreCase(mapping.path("sourceObjectName").asString(""))
                || (SCIM_CORE + type).equalsIgnoreCase(mapping.path("targetObjectName").asString(""));
    }

    private static List<String> targetAttributes(JsonNode mapping) {
        List<String> names = new ArrayList<>();
        for (JsonNode attribute : mapping.path("attributeMappings")) {
            names.add(attribute.path("targetAttributeName").asString(""));
        }
        return names;
    }
}
