package com.adrian.entrascimsetup.safety;

import com.adrian.entrascimsetup.config.AppProperties;
import org.springframework.stereotype.Component;

/**
 * Protects the shared tenant: only resources whose displayName starts with our prefix may be
 * created, modified, assigned or deleted.
 */
@Component
public class ResourceNamingGuard {

    private final String prefix;

    public ResourceNamingGuard(AppProperties properties) {
        String configured = properties.resourcePrefix();
        // Checked again here because an empty prefix would allow every resource in the tenant,
        // and bean validation does not run if AppProperties is created by hand.
        if (configured == null || !configured.startsWith(AppProperties.REQUIRED_PREFIX)) {
            throw new IllegalArgumentException(
                    "Resource prefix must start with '" + AppProperties.REQUIRED_PREFIX + "'");
        }
        this.prefix = configured;
    }

    /**
     * Call before every write or delete. For an existing resource, pass the displayName that Graph
     * returned for it, not the name we expect it to have.
     *
     * <p>The match is exact: case matters and whitespace is not trimmed.
     *
     * @return the same name, unchanged
     * @throws UnsafeResourceNameException if the name is null, blank, unprefixed or only the prefix
     */
    public String requireAllowed(String displayName) {
        if (displayName == null || displayName.isBlank()) {
            throw new UnsafeResourceNameException(
                    "Resource displayName is missing; it must start with '" + prefix + "'");
        }
        if (!displayName.startsWith(prefix)) {
            throw new UnsafeResourceNameException(
                    "Refusing to touch resource '" + displayName + "': displayName must start with '" + prefix + "'");
        }
        if (displayName.substring(prefix.length()).isBlank()) {
            throw new UnsafeResourceNameException(
                    "Resource displayName '" + displayName + "' has nothing after the prefix");
        }
        return displayName;
    }

    /**
     * Builds the name for a resource we are about to create: {@code scim-app} becomes
     * {@code adrian-scim-app}. Surrounding whitespace is removed, and a prefix that is already
     * there (in any case) is not added twice.
     *
     * <p>Do not use this to make an existing resource's name pass {@link #requireAllowed}.
     */
    public String prefixed(String name) {
        if (name == null || name.isBlank()) {
            throw new UnsafeResourceNameException("Cannot build a resource name from a blank value");
        }
        String base = name.strip();
        if (base.regionMatches(true, 0, prefix, 0, prefix.length())) {
            base = base.substring(prefix.length());
        }
        return requireAllowed(prefix + base);
    }
}
