package com.adrian.entrascimsetup.setup;

import com.adrian.entrascimsetup.config.ScimProperties;
import com.adrian.entrascimsetup.safety.ResourceNamingGuard;
import com.adrian.entrascimsetup.scim.ScimTokenService;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/** Writes the manual instructions, starting where the automation stopped. */
@Component
class ManualFallbackWriter {

    static final String TOKEN_NOTE = "The secret token was shown once, when it was created, and replaced all earlier "
            + "ones. If you do not have it, POST /api/entra/setup/fallback-token creates a new one.";

    private final ScimProperties scim;
    private final ScimTokenService scimTokens;
    private final ResourceNamingGuard guard;
    private final GroupAndAssignmentService groups;

    ManualFallbackWriter(ScimProperties scim, ScimTokenService scimTokens, ResourceNamingGuard guard,
                         GroupAndAssignmentService groups) {
        this.scim = scim;
        this.scimTokens = scimTokens;
        this.guard = guard;
        this.groups = groups;
    }

    /**
     * Connecting Entra is always among the remaining steps, even after a successful run: whoever needs this
     * guide has a token that Entra does not know yet.
     */
    ManualFallbackGuide write(SetupRunState run) {
        boolean appDone = run.hasSucceeded(SetupStepName.ENSURE_ENTERPRISE_APP);
        boolean groupDone = run.hasSucceeded(SetupStepName.ENSURE_GROUP_AND_ASSIGNMENT);
        List<String> completed = new ArrayList<>();
        List<String> remaining = new ArrayList<>();

        if (!ProvisioningJobService.isPublicHttps(scim.publicBaseUrl())) {
            remaining.add("Entra cannot reach the address above. Set SCIM_PUBLIC_BASE_URL to a public https address, "
                    + "such as the one of your tunnel, and restart this app. A restart ends the secret token, so "
                    + "create a new one afterwards with POST /api/entra/setup/fallback-token.");
        }
        if (appDone) {
            completed.add(SetupStepName.ENSURE_ENTERPRISE_APP.label());
        } else {
            addAppSteps(remaining);
        }
        if (groupDone) {
            completed.add(SetupStepName.ENSURE_GROUP_AND_ASSIGNMENT.label());
        } else {
            addGroupSteps(remaining, run.resources().groupId() != null);
        }
        addProvisioningSteps(remaining);
        return new ManualFallbackGuide(scim.endpointUrl(), scimTokens.getTokenMetadata().fingerprint(), TOKEN_NOTE,
                List.copyOf(completed), List.copyOf(remaining));
    }

    /** "Search first", because the app may exist from an earlier run or an unclear answer. */
    private void addAppSteps(List<String> steps) {
        steps.add(("In the Entra admin center, open Enterprise apps and search for '%s'. Only if it is not there: "
                + "select New application -> Create your own application, enter exactly this name, and choose the "
                + "option for an app that is not in the gallery.").formatted(appName()));
    }

    private void addGroupSteps(List<String> steps, boolean groupExists) {
        if (!groupExists) {
            steps.add(("Open Groups and search for '%s'. Only if it is not there: create a security group with exactly "
                    + "this name and the membership type 'Dynamic User', with the rule %s. Without an Entra ID P1 "
                    + "licence, choose 'Assigned' and add the members by hand.")
                    .formatted(groupName(), groups.membershipRule()));
        }
        steps.add("Open '%s' -> Users and groups, and assign the group '%s' if it is not in the list."
                .formatted(appName(), groupName()));
    }

    private void addProvisioningSteps(List<String> steps) {
        steps.add("Open '%s' -> Provisioning -> Connectivity (or New configuration, if there is none yet). Enter the "
                .formatted(appName()) + "Tenant URL " + scim.endpointUrl() + " and the secret token, select Test "
                + "Connection, and save.");
        steps.add("In Provisioning -> Properties, check that the scope is 'Sync only assigned users and groups'.");
        steps.add("In Provisioning -> Scoping filters, look at Scope settings -> Groups. If it does not say 'Disabled', "
                + "select Edit and disable it, because this app only accepts users. The group stays assigned: it "
                + "decides which users are sent.");
        steps.add("In Provisioning -> Overview, select Start provisioning, unless it is already running.");
    }

    private String appName() {
        return guard.prefixed(EnterpriseAppService.BASE_NAME);
    }

    private String groupName() {
        return guard.prefixed(GroupAndAssignmentService.BASE_NAME);
    }
}
