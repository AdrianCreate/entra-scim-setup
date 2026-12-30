package com.adrian.entrascimsetup.setup;

/** The answer to starting a setup, and the only one that contains the run's SCIM token. */
record SetupStartResponse(
        String runId,
        SetupRunState run,
        String oneTimeScimSecretToken,
        String tokenDisplayWarning) {

    static final String TOKEN_WARNING = "Shown once only. Copy now if you may need manual fallback.";

    /** Replaces the generated record toString, which would include the token. */
    @Override
    public String toString() {
        return "SetupStartResponse[runId=" + runId + ", oneTimeScimSecretToken=****]";
    }
}
