package com.adrian.entrascimsetup.setup;

import java.util.List;

/** The Microsoft template that new enterprise apps are created from. */
public record ApplicationTemplate(String id, String displayName, List<String> supportedProvisioningTypes) {

    /** "sync" is Microsoft's word for automatic (SCIM) provisioning. */
    boolean supportsProvisioning() {
        return supportedProvisioningTypes != null && supportedProvisioningTypes.contains("sync");
    }
}
