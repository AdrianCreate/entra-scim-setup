package com.adrian.entrascimsetup.setup;

import static com.adrian.entrascimsetup.setup.EnterpriseAppDirectory.escapeQuotes;
import static com.adrian.entrascimsetup.setup.EnterpriseAppDirectory.requireList;

import com.adrian.entrascimsetup.graph.MicrosoftGraphClient;
import java.util.List;
import org.springframework.stereotype.Component;

/** Reads groups and app assignments from Graph. Each method is one GET without retries; callers add those. */
@Component
class GroupDirectory {

    private final MicrosoftGraphClient graph;

    GroupDirectory(MicrosoftGraphClient graph) {
        this.graph = graph;
    }

    /** @param membershipRule null for groups whose members are added by hand */
    record Group(String id, String displayName, List<String> groupTypes, String membershipRule) {

        boolean isDynamic() {
            return groupTypes != null && groupTypes.contains("DynamicMembership");
        }
    }

    /** Says that a principal (here: our group) has a role in an app. */
    record Assignment(String id, String principalId, String appRoleId) {
    }

    private record Groups(List<Group> value) {
    }

    private record Assignments(List<Assignment> value) {
    }

    /** Graph ignores upper and lower case here, so callers must compare the returned names themselves. */
    List<Group> findGroups(String displayName) {
        Groups page = graph.get(
                "/groups?$filter=displayName eq '{name}'&$select=id,displayName,groupTypes,membershipRule",
                Groups.class, escapeQuotes(displayName));
        return requireList(page == null ? null : page.value());
    }

    Group getGroup(String id) {
        return graph.get("/groups/{id}?$select=id,displayName,groupTypes,membershipRule", Group.class, id);
    }

    List<Assignment> findAssignments(String servicePrincipalId) {
        Assignments page = graph.get("/servicePrincipals/{id}/appRoleAssignedTo", Assignments.class,
                servicePrincipalId);
        return requireList(page == null ? null : page.value());
    }
}
