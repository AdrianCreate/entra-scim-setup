package com.adrian.entrascimsetup.setup;

import java.util.List;

/**
 * @param applicationObjectId id of the application object (needed to delete the app)
 * @param servicePrincipalId  id of the service principal (needed for assignment and provisioning)
 * @param appId               the "client ID", the same for both objects
 * @param created             false if an existing app was reused
 * @param readinessAttempts   how often we had to ask before the new app was readable; 0 if reused
 */
public record EnterpriseAppResult(
        String applicationObjectId,
        String servicePrincipalId,
        String appId,
        String displayName,
        boolean created,
        int readinessAttempts,
        List<AppRole> appRoles) {
}
