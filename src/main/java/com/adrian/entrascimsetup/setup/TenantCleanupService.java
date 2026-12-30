package com.adrian.entrascimsetup.setup;

import com.adrian.entrascimsetup.config.EntraProperties;
import com.adrian.entrascimsetup.config.RetryProperties;
import com.adrian.entrascimsetup.graph.GraphApiException;
import com.adrian.entrascimsetup.graph.GraphErrorCategory;
import com.adrian.entrascimsetup.graph.MicrosoftGraphClient;
import com.adrian.entrascimsetup.retry.GraphOperationException;
import com.adrian.entrascimsetup.retry.GraphRetryExecutor;
import com.adrian.entrascimsetup.safety.ResourceNamingGuard;
import com.adrian.entrascimsetup.safety.UnsafeResourceNameException;
import com.adrian.entrascimsetup.setup.CleanupSummary.Item;
import com.adrian.entrascimsetup.setup.CleanupSummary.Outcome;
import com.adrian.entrascimsetup.setup.EnterpriseAppDirectory.Application;
import com.adrian.entrascimsetup.setup.EnterpriseAppDirectory.ServicePrincipal;
import com.adrian.entrascimsetup.setup.GroupDirectory.Group;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Deletes the SCIM app and group that the setup creates, including duplicates of them. The group's
 * assignment disappears with them. Every object is checked with the name and appId that Graph returned
 * for it, never with expected ones.
 *
 * <p>Microsoft keeps deleted applications and groups for 30 days, so they can still be restored.
 */
@Service
class TenantCleanupService {

    private static final Logger log = LoggerFactory.getLogger(TenantCleanupService.class);

    private final EnterpriseAppDirectory apps;
    private final GroupDirectory groups;
    private final MicrosoftGraphClient graph;
    private final GraphRetryExecutor retry;
    private final RetryProperties policies;
    private final ResourceNamingGuard guard;
    private final EntraProperties entra;

    TenantCleanupService(EnterpriseAppDirectory apps, GroupDirectory groups, MicrosoftGraphClient graph,
                         GraphRetryExecutor retry, RetryProperties policies, ResourceNamingGuard guard,
                         EntraProperties entra) {
        this.apps = apps;
        this.groups = groups;
        this.graph = graph;
        this.retry = retry;
        this.policies = policies;
        this.guard = guard;
        this.entra = entra;
    }

    CleanupSummary cleanUp() {
        String appName = guard.prefixed(EnterpriseAppService.BASE_NAME);
        String groupName = guard.prefixed(GroupAndAssignmentService.BASE_NAME);
        // Search for everything first: parts may be left over from an earlier, interrupted cleanup.
        List<Application> applications = retry.execute("find applications to delete", policies.standard(),
                () -> apps.findApplications(appName));
        List<ServicePrincipal> servicePrincipals = retry.execute("find service principals to delete",
                policies.standard(), () -> apps.findServicePrincipals(appName));
        List<Group> foundGroups = retry.execute("find groups to delete", policies.standard(),
                () -> groups.findGroups(groupName));

        List<Item> items = new ArrayList<>();
        for (Application app : applications) {
            items.add(delete("application", "/applications/{id}", app.id(), app.appId(), app.displayName(),
                    reasonNotToDeleteApp(app.appId(), app.displayName(), appName)));
        }
        for (ServicePrincipal sp : servicePrincipals) {
            items.add(delete("servicePrincipal", "/servicePrincipals/{id}", sp.id(), sp.appId(), sp.displayName(),
                    reasonNotToDeleteApp(sp.appId(), sp.displayName(), appName)));
        }
        for (Group group : foundGroups) {
            items.add(delete("group", "/groups/{id}", group.id(), null, group.displayName(),
                    reasonNotToDelete(group.displayName(), groupName)));
        }
        return new CleanupSummary(items.stream().noneMatch(item -> item.outcome() == Outcome.FAILED), items);
    }

    /** @param refusal why the object must stay, or null if it may be deleted */
    private Item delete(String type, String path, String id, String appId, String displayName, String refusal) {
        if (refusal != null) {
            log.warn("Cleanup skipped {} {}: {}", type, id, refusal);
            return new Item(type, id, appId, displayName, Outcome.SKIPPED, refusal);
        }
        try {
            retry.execute("delete " + type, policies.standard(), () -> {
                graph.delete(path, id);
                return null;
            });
            log.info("Cleanup deleted {} {} '{}'", type, id, displayName);
            return new Item(type, id, appId, displayName, Outcome.DELETED, null);
        } catch (GraphOperationException e) {
            GraphApiException error = e.getLastError();
            if (error.getCategory() == GraphErrorCategory.PERMANENT_AUTH) {
                throw e; // signed out, so nothing else can work either
            }
            if (Integer.valueOf(404).equals(error.getContext().httpStatus())) {
                return new Item(type, id, appId, displayName, Outcome.ALREADY_GONE, null);
            }
            return new Item(type, id, appId, displayName, Outcome.FAILED, e.getMessage());
        }
    }

    private String reasonNotToDelete(String displayName, String targetName) {
        try {
            guard.requireAllowed(displayName);
        } catch (UnsafeResourceNameException e) {
            return e.getMessage();
        }
        return targetName.equals(displayName) ? null : "Its name is not exactly '" + targetName + "'";
    }

    private String reasonNotToDeleteApp(String appId, String displayName, String targetName) {
        if (appId == null || appId.isBlank()) {
            return "It has no appId, so we cannot rule out that it is the app used for sign-in";
        }
        if (entra.clientId().equalsIgnoreCase(appId)) {
            return "It is the app registration used for sign-in (ENTRA_CLIENT_ID)";
        }
        return reasonNotToDelete(displayName, targetName);
    }
}
