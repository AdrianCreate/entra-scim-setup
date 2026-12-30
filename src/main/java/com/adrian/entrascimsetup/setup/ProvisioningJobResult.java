package com.adrian.entrascimsetup.setup;

import java.util.List;

/**
 * @param jobCreated           false if an existing job was reused
 * @param jobReadinessAttempts how often we had to ask before the new job was readable; 0 if reused
 * @param credentialsValidated true if Entra reached our SCIM receiver and the token worked
 * @param userRuleId           the rule that sends users; needed for provisioning on demand
 * @param disabledGroupSync    true if this run switched off the sending of groups
 * @param mappedUserAttributes the user attributes Entra will send
 * @param jobStarted           true if this run started the job
 * @param alreadyRunning       true if the job was running normally, so it was not started again
 */
record ProvisioningJobResult(
        String servicePrincipalId,
        String jobId,
        boolean jobCreated,
        int jobReadinessAttempts,
        boolean credentialsValidated,
        String userRuleId,
        boolean disabledGroupSync,
        List<String> mappedUserAttributes,
        boolean jobStarted,
        boolean alreadyRunning) {
}
