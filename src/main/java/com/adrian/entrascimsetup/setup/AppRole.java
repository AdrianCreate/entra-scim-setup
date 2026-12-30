package com.adrian.entrascimsetup.setup;

import java.util.List;

/** A role of the enterprise app. Which roles exist, and their IDs and order, varies per app. */
public record AppRole(String id, String value, String displayName, Boolean isEnabled,
                      List<String> allowedMemberTypes) {
}
