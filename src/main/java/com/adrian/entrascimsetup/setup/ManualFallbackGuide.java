package com.adrian.entrascimsetup.setup;

import java.util.List;

/**
 * How to finish the setup by hand in the Entra portal. Describes the token, but does not contain it.
 *
 * @param tokenFingerprint start of the active token's hash, to tell which token is meant
 */
record ManualFallbackGuide(
        String scimEndpointUrl,
        String tokenFingerprint,
        String tokenNote,
        List<String> alreadyCompletedSteps,
        List<String> remainingManualSteps) {
}
