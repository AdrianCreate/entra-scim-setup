package com.adrian.entrascimsetup.setup;

import static com.adrian.entrascimsetup.setup.ResourceCreator.isPresent;

import com.adrian.entrascimsetup.config.AppProperties;
import com.adrian.entrascimsetup.config.RetryProperties;
import com.adrian.entrascimsetup.config.ScimProperties;
import com.adrian.entrascimsetup.graph.GraphErrorCategory;
import com.adrian.entrascimsetup.graph.MicrosoftGraphClient;
import com.adrian.entrascimsetup.retry.GraphOperationException;
import com.adrian.entrascimsetup.retry.GraphRetryExecutor;
import com.adrian.entrascimsetup.safety.ResourceNamingGuard;
import com.adrian.entrascimsetup.setup.AppRoleSelector.SelectedRole;
import com.adrian.entrascimsetup.setup.GroupAssignmentResult.GroupType;
import com.adrian.entrascimsetup.setup.GroupDirectory.Assignment;
import com.adrian.entrascimsetup.setup.GroupDirectory.Group;
import com.adrian.entrascimsetup.setup.ResourceCreator.Ready;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Finds or creates the group of users to provision, and gives it access to our enterprise app. */
@Service
class GroupAndAssignmentService {

    /** Becomes "adrian-scim-group" with the default prefix. */
    static final String BASE_NAME = "scim-group";

    private static final Logger log = LoggerFactory.getLogger(GroupAndAssignmentService.class);

    private final GroupDirectory directory;
    private final MicrosoftGraphClient graph;
    private final ResourceCreator creator;
    private final AppRoleSelector roleSelector;
    private final GraphRetryExecutor retry;
    private final RetryProperties policies;
    private final ResourceNamingGuard guard;
    private final AppProperties app;
    private final ScimProperties scim;

    GroupAndAssignmentService(GroupDirectory directory, MicrosoftGraphClient graph, ResourceCreator creator,
                              AppRoleSelector roleSelector, GraphRetryExecutor retry, RetryProperties policies,
                              ResourceNamingGuard guard, AppProperties app, ScimProperties scim) {
        this.directory = directory;
        this.graph = graph;
        this.creator = creator;
        this.roleSelector = roleSelector;
        this.retry = retry;
        this.policies = policies;
        this.guard = guard;
        this.app = app;
        this.scim = scim;
    }

    private record EnsuredGroup(Group group, boolean created, int readinessAttempts, String warning) {
    }

    private record EnsuredAssignment(Assignment assignment, boolean created) {
    }

    GroupAssignmentResult ensureGroupIsAssigned(EnterpriseAppResult enterpriseApp) {
        return ensureGroupIsAssigned(enterpriseApp, group -> { });
    }

    /**
     * Synchronized, so that clicking twice cannot create two groups.
     *
     * @param onGroupExists told as soon as the group exists, even if it cannot be assigned afterwards
     */
    synchronized GroupAssignmentResult ensureGroupIsAssigned(EnterpriseAppResult enterpriseApp,
                                                             Consumer<Group> onGroupExists) {
        EnsuredGroup ensured = findOrCreateGroup(onGroupExists);
        Group group = ensured.group();

        SelectedRole role = roleSelector.select(enterpriseApp.appRoles());
        log.info("Selected app role '{}' ({}): {}", role.displayName(), role.appRoleId(), role.selectionReason());
        EnsuredAssignment assignment = assign(group, enterpriseApp, role);

        return new GroupAssignmentResult(group.id(), group.displayName(), ensured.created(),
                group.isDynamic() ? GroupType.DYNAMIC : GroupType.ASSIGNED, !group.isDynamic(), ensured.warning(),
                ensured.readinessAttempts(), role, assignment.assignment().id(), assignment.created());
    }

    private EnsuredGroup findOrCreateGroup(Consumer<Group> onGroupExists) {
        String name = guard.prefixed(BASE_NAME);
        List<Group> matches = retry.execute("find group by name", policies.standard(),
                        () -> directory.findGroups(name)).stream()
                .filter(found -> name.equals(found.displayName()))
                .toList();
        if (matches.size() > 1) {
            throw new SetupStepException(HttpStatus.CONFLICT, "duplicate_groups",
                    "Found %d groups named '%s', so it is unclear which one to use. Group IDs: %s"
                            .formatted(matches.size(), name, matches.stream().map(Group::id).toList()), null);
        }
        if (matches.size() == 1) {
            Group existing = matches.getFirst();
            onGroupExists.accept(existing);
            return new EnsuredGroup(existing, false, 0, warningForExisting(existing));
        }

        String warning = null;
        Group created;
        try {
            created = createGroup(name, true);
        } catch (GraphOperationException e) {
            if (e.getLastError().getCategory() != GraphErrorCategory.PERMANENT_LICENSE_OR_INPUT) {
                throw e;
            }
            // Graph's own words are included, because a rejected rule would also end up here.
            warning = "Microsoft refused a group with automatic membership, usually because the tenant has no "
                    + "Entra ID P1 licence. An ordinary group was created instead: add its members by hand. "
                    + "Microsoft's answer: " + e.getLastError().getContext().errorMessage();
            log.warn(warning);
            created = createGroup(name, false);
        }
        if (created == null || !isPresent(created.id())) {
            throw new SetupStepException(HttpStatus.BAD_GATEWAY, "unexpected_response",
                    "Graph accepted the new group '" + name + "' but did not return its ID. Run this step again.", null);
        }
        String groupId = created.id();
        log.info("Created group '{}': {}", name, groupId);
        onGroupExists.accept(created);

        Ready<Group> ready = creator.waitUntilUsable("group",
                () -> directory.getGroup(groupId),
                group -> isPresent(group.id()) && isPresent(group.displayName()),
                () -> directory.findGroups(name),
                group -> groupId.equals(group.id()));
        return new EnsuredGroup(ready.value(), true, ready.attempts(), warning);
    }

    private Group createGroup(String name, boolean dynamic) {
        Map<String, Object> body = new HashMap<>();
        body.put("displayName", name);
        body.put("mailEnabled", false);
        body.put("mailNickname", name.replaceAll("[^A-Za-z0-9-]", "")); // required, although it gets no mail
        body.put("securityEnabled", true);
        body.put("groupTypes", dynamic ? List.of("DynamicMembership") : List.of());
        if (dynamic) {
            body.put("membershipRule", membershipRule());
            body.put("membershipRuleProcessingState", "On");
        }
        return creator.create("group", name, () -> graph.post("/groups", body, Group.class));
    }

    /**
     * The prefix condition keeps other people's accounts in the shared test tenant out of our group.
     * For a real customer, the domain condition alone would be the right rule.
     */
    String membershipRule() {
        String ourUsers = "(user.userPrincipalName -startsWith \"" + app.resourcePrefix() + "\")";
        return scim.targetDomain().isEmpty()
                ? ourUsers
                : ourUsers + " -and (user.userPrincipalName -endsWith \"@" + scim.targetDomain() + "\")";
    }

    /** An existing group is used as it is; we only point out differences. */
    private String warningForExisting(Group group) {
        if (!group.isDynamic()) {
            return "The existing group has no automatic membership: add its members by hand.";
        }
        if (!membershipRule().equals(group.membershipRule())) {
            return "The existing group has a different membership rule than configured and was not changed. "
                    + "Its rule: " + group.membershipRule();
        }
        return null;
    }

    private EnsuredAssignment assign(Group group, EnterpriseAppResult enterpriseApp, SelectedRole role) {
        guard.requireAllowed(group.displayName());
        guard.requireAllowed(enterpriseApp.displayName());
        String servicePrincipalId = enterpriseApp.servicePrincipalId();
        // Looks before every attempt, so repeating after a timeout cannot assign twice.
        return retry.executeAfterCreate("assign group to app", policies.postCreate(), () -> {
            Optional<Assignment> existing = directory.findAssignments(servicePrincipalId).stream()
                    .filter(assignment -> group.id().equals(assignment.principalId()))
                    .findFirst();
            if (existing.isPresent()) {
                return new EnsuredAssignment(existing.get(), false);
            }
            Assignment created = graph.post("/servicePrincipals/{id}/appRoleAssignedTo", Map.of(
                    "principalId", group.id(),
                    "resourceId", servicePrincipalId,
                    "appRoleId", role.appRoleId()), Assignment.class, servicePrincipalId);
            if (created == null) {
                throw new SetupStepException(HttpStatus.BAD_GATEWAY, "unexpected_response",
                        "Graph accepted the assignment but did not return it. Run this step again.", null);
            }
            return new EnsuredAssignment(created, true);
        });
    }
}
