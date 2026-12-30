package com.adrian.entrascimsetup.setup;

import java.util.List;
import org.springframework.stereotype.Component;

/** Chooses which role of the app our group gets, using only the roles the app really has. */
@Component
class AppRoleSelector {

    /**
     * Means "assigned, but without a specific role". Microsoft documents it only for apps that declare
     * no roles at all, so Graph may refuse it for an app that has roles but no usable one.
     */
    static final String DEFAULT_ACCESS_ROLE_ID = "00000000-0000-0000-0000-000000000000";

    /** Microsoft adds this one to custom apps for its own use. */
    private static final String INTERNAL_ROLE = "msiam_access";

    /** @param selectionReason why this role was picked, for logs and the UI */
    record SelectedRole(String appRoleId, String displayName, String selectionReason) {
    }

    SelectedRole select(List<AppRole> appRoles) {
        List<AppRole> usable = appRoles == null ? List.of() : appRoles.stream()
                .filter(role -> Boolean.TRUE.equals(role.isEnabled()))
                .filter(AppRoleSelector::isForUsers)
                .filter(role -> !isNamed(role, INTERNAL_ROLE))
                .toList();
        if (usable.isEmpty()) {
            return new SelectedRole(DEFAULT_ACCESS_ROLE_ID, "Default Access",
                    "The app has no enabled role for users, so the group gets access without a specific role");
        }
        return usable.stream()
                .filter(role -> isNamed(role, "User"))
                .findFirst()
                .map(role -> new SelectedRole(role.id(), role.displayName(), "Enabled role named 'User'"))
                .orElseGet(() -> new SelectedRole(usable.getFirst().id(), usable.getFirst().displayName(),
                        "No role is named 'User', so the first enabled role for users was used"));
    }

    private static boolean isForUsers(AppRole role) {
        return role.allowedMemberTypes() != null
                && role.allowedMemberTypes().stream().anyMatch("User"::equalsIgnoreCase);
    }

    /** Checks both fields, because in our tenant the "value" of these roles was empty. */
    private static boolean isNamed(AppRole role, String name) {
        return name.equalsIgnoreCase(role.displayName()) || name.equalsIgnoreCase(role.value());
    }
}
