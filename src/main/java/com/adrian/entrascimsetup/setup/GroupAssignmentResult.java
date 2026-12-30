package com.adrian.entrascimsetup.setup;

import com.adrian.entrascimsetup.setup.AppRoleSelector.SelectedRole;

/**
 * @param groupCreated              false if an existing group was reused
 * @param dynamicMembershipFallback true if members must be added by hand
 * @param warning                   something the admin should know, otherwise null
 * @param groupReadinessAttempts    how often we had to ask before the new group was readable; 0 if reused
 * @param assignmentCreated         false if the group was already assigned
 */
record GroupAssignmentResult(
        String groupId,
        String groupDisplayName,
        boolean groupCreated,
        GroupType groupType,
        boolean dynamicMembershipFallback,
        String warning,
        int groupReadinessAttempts,
        SelectedRole selectedRole,
        String assignmentId,
        boolean assignmentCreated) {

    enum GroupType {
        /** Entra adds and removes members by a rule. */
        DYNAMIC,
        /** Members are added by hand. */
        ASSIGNED
    }
}
