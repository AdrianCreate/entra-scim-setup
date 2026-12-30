package com.adrian.entrascimsetup.setup;

/** A new SCIM token together with the instructions for using it. */
record FallbackTokenResponse(
        String scimEndpointUrl,
        String oneTimeScimSecretToken,
        String tokenDisplayWarning,
        ManualFallbackGuide manualFallback) {

    static final String TOKEN_WARNING = "Shown once only. Copy it now. The previous token no longer works, so Entra "
            + "cannot send users until you enter this one there or run the setup again.";

    /** Replaces the generated record toString, which would include the token. */
    @Override
    public String toString() {
        return "FallbackTokenResponse[scimEndpointUrl=" + scimEndpointUrl + ", oneTimeScimSecretToken=****]";
    }
}
