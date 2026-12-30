package com.adrian.entrascimsetup.setup;

import com.adrian.entrascimsetup.setup.GroupAssignmentResult.GroupType;
import com.adrian.entrascimsetup.setup.GroupDirectory.Group;

/**
 * What this run has confirmed to exist in the tenant, also if the step that made it failed afterwards.
 * Null means "not confirmed by this run", which is not the same as "does not exist".
 *
 * @param selectedRoleName the role with which the group is assigned to the app; null if not assigned yet
 */
record TenantResourceSnapshot(
        String appDisplayName,
        String applicationObjectId,
        String servicePrincipalId,
        String groupDisplayName,
        String groupId,
        GroupType groupType,
        String selectedRoleName,
        String jobId,
        Boolean jobRunning) {

    static final TenantResourceSnapshot EMPTY =
            new TenantResourceSnapshot(null, null, null, null, null, null, null, null, null);

    TenantResourceSnapshot withApp(EnterpriseAppResult app) {
        return new TenantResourceSnapshot(app.displayName(), app.applicationObjectId(), app.servicePrincipalId(),
                groupDisplayName, groupId, groupType, selectedRoleName, jobId, jobRunning);
    }

    TenantResourceSnapshot withGroup(Group group) {
        return new TenantResourceSnapshot(appDisplayName, applicationObjectId, servicePrincipalId,
                group.displayName(), group.id(), group.isDynamic() ? GroupType.DYNAMIC : GroupType.ASSIGNED,
                selectedRoleName, jobId, jobRunning);
    }

    TenantResourceSnapshot withAssignedRole(String roleName) {
        return new TenantResourceSnapshot(appDisplayName, applicationObjectId, servicePrincipalId, groupDisplayName,
                groupId, groupType, roleName, jobId, jobRunning);
    }

    TenantResourceSnapshot withJob(String jobId, boolean running) {
        return new TenantResourceSnapshot(appDisplayName, applicationObjectId, servicePrincipalId, groupDisplayName,
                groupId, groupType, selectedRoleName, jobId, running);
    }
}
