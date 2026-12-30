package com.adrian.entrascimsetup.setup;

/** The steps of a setup run, in the order in which they are done. */
enum SetupStepName {

    PREFLIGHT_CHECK("Check sign-in, address and token"),
    ENSURE_ENTERPRISE_APP("Create or reuse the enterprise app"),
    ENSURE_GROUP_AND_ASSIGNMENT("Create or reuse the group and assign it to the app"),
    CONFIGURE_PROVISIONING_JOB("Connect Entra to the SCIM receiver and start provisioning");

    private final String label;

    SetupStepName(String label) {
        this.label = label;
    }

    String label() {
        return label;
    }
}
