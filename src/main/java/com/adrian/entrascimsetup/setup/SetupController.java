package com.adrian.entrascimsetup.setup;

import com.adrian.entrascimsetup.scim.ScimTokenService;
import com.adrian.entrascimsetup.scim.ScimTokenService.GeneratedToken;
import com.adrian.entrascimsetup.scim.ScimTokenService.TokenMetadata;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Runs single setup steps. Those that change the tenant or the token are refused while a setup is running. */
@RestController
class SetupController {

    private final EnterpriseAppService enterpriseApps;
    private final GroupAndAssignmentService groups;
    private final ProvisioningJobService provisioning;
    private final ScimTokenService scimTokens;
    private final ScimSetupOrchestrator orchestrator;

    SetupController(EnterpriseAppService enterpriseApps, GroupAndAssignmentService groups,
                    ProvisioningJobService provisioning, ScimTokenService scimTokens,
                    ScimSetupOrchestrator orchestrator) {
        this.enterpriseApps = enterpriseApps;
        this.groups = groups;
        this.provisioning = provisioning;
        this.scimTokens = scimTokens;
        this.orchestrator = orchestrator;
    }

    /** Describes the token, but does not contain it. */
    record ProvisioningJobResponse(ProvisioningJobResult provisioningJob, TokenMetadata scimToken) {
    }

    record OnDemandRequest(String userObjectId) {
    }

    @PostMapping("/api/entra/steps/app")
    EnterpriseAppResult findOrCreateApp() {
        return orchestrator.whileIdle(enterpriseApps::findOrCreate);
    }

    /** Also finds or creates the app, so this step can be run on its own. */
    @PostMapping("/api/entra/steps/group-assignment")
    GroupAssignmentResult assignGroup() {
        return orchestrator.whileIdle(() -> groups.ensureGroupIsAssigned(enterpriseApps.findOrCreate()));
    }

    /**
     * Gives Entra a new SCIM token on every run, because we cannot read the old one. That ends the old
     * token at once, so everything that can be checked first is checked first.
     */
    @PostMapping("/api/entra/steps/provisioning-job")
    ProvisioningJobResponse setUpProvisioningJob() {
        return orchestrator.whileIdle(() -> {
            provisioning.requirePublicAddress();
            EnterpriseAppResult app = enterpriseApps.requireExisting();
            String token = scimTokens.generateAndActivate().token();
            return new ProvisioningJobResponse(provisioning.setUp(app, token), scimTokens.getTokenMetadata());
        });
    }

    /** Shows the new token this one time. The previous token stops working. */
    @PostMapping("/api/scim/token/generate")
    ResponseEntity<GeneratedToken> generateToken() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(orchestrator.whileIdle(scimTokens::generateAndActivate));
    }

    @PostMapping("/api/entra/steps/provision-on-demand")
    OnDemandResult provisionOnDemand(@RequestBody OnDemandRequest request) {
        String userId = request.userObjectId();
        if (userId == null || !userId.matches("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) {
            throw new SetupStepException(HttpStatus.BAD_REQUEST, "invalid_user_id",
                    "userObjectId must be the Object ID of a user, as shown in the Entra portal.", null);
        }
        return provisioning.provisionUserOnDemand(enterpriseApps.requireExisting(), userId);
    }

    @DeleteMapping("/api/entra/cleanup")
    CleanupSummary cleanUp() {
        return orchestrator.cleanUp();
    }
}
