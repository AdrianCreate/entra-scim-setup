package com.adrian.entrascimsetup.setup;

import java.util.ArrayList;
import java.util.List;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;

/**
 * What Entra says about provisioning one user immediately.
 *
 * @param status      Entra's word for it, for example "Success" or "Skipped"; "Unknown" if we could not
 *                    read the answer. The user may have been sent all the same.
 * @param errorCode   why it was skipped or failed, otherwise null
 * @param description explanation of the errorCode, or what was unreadable; otherwise null
 * @param steps       what Entra did, in order; empty if it did not say
 */
record OnDemandResult(String status, String errorCode, String description, List<Step> steps) {

    private static final int MAX_QUOTED_LENGTH = 300;

    record Step(String name, String type, String status, String description) {
    }

    /**
     * Graph answers with a "key" and a "value" that are both texts containing JSON. The value also
     * holds the user's personal data, so only the steps are taken from it.
     *
     * <p>That is the documented form. Live, the key was only the name of a Microsoft class, without any
     * result (docs/ai-mistakes-log.md). Then we say so instead of guessing.
     *
     * @param answer null if Graph sent no body
     */
    static OnDemandResult parse(JsonMapper jsonMapper, JsonNode answer) {
        if (answer == null) {
            return new OnDemandResult("Unknown", null,
                    "Entra accepted the request but sent no result.", List.of());
        }
        JsonNode outcome = readJson(jsonMapper, answer.path("key"));
        JsonNode details = readJson(jsonMapper, answer.path("value"));
        List<Step> steps = new ArrayList<>();
        for (JsonNode step : details.path("provisioningSteps")) {
            steps.add(new Step(text(step, "name"), text(step, "type"), text(step, "status"), text(step, "description")));
        }
        String status = text(outcome, "result");
        if (status == null) {
            // Only field names from the value, because its contents are personal data.
            String key = answer.path("key").toString();
            return new OnDemandResult("Unknown", null,
                    ("Entra accepted the request, but its answer does not say what happened to the user. "
                            + "Look at /api/scim/users and /api/scim/events to see whether the user arrived. "
                            + "Its fields: %s, key: %s, type of value: %s, fields in value: %s").formatted(
                            answer.propertyNames(), key.substring(0, Math.min(key.length(), MAX_QUOTED_LENGTH)),
                            details.getNodeType(),
                            (details.isArray() ? details.path(0) : details).propertyNames()), steps);
        }
        return new OnDemandResult(status, text(outcome.path("details"), "errorCode"),
                text(outcome.path("details"), "errorMessage"), steps);
    }

    private static String text(JsonNode node, String field) {
        return node.path(field).stringValue(null);
    }

    /** Accepts JSON inside a text, and also plain JSON. */
    private static JsonNode readJson(JsonMapper jsonMapper, JsonNode node) {
        if (!node.isString()) {
            return node;
        }
        try {
            return jsonMapper.readTree(node.stringValue());
        } catch (JacksonException e) {
            return MissingNode.getInstance();
        }
    }
}
