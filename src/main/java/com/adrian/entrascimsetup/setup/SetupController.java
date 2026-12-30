package com.adrian.entrascimsetup.setup;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** Runs single setup steps. These change the tenant. */
@RestController
class SetupController {

    private final EnterpriseAppService enterpriseApps;
    private final GroupAndAssignmentService groups;
    private final TenantCleanupService cleanup;

    SetupController(EnterpriseAppService enterpriseApps, GroupAndAssignmentService groups,
                    TenantCleanupService cleanup) {
        this.enterpriseApps = enterpriseApps;
        this.groups = groups;
        this.cleanup = cleanup;
    }

    @PostMapping("/api/entra/steps/app")
    EnterpriseAppResult findOrCreateApp() {
        return enterpriseApps.findOrCreate();
    }

    /** Also finds or creates the app, so this step can be run on its own. */
    @PostMapping("/api/entra/steps/group-assignment")
    GroupAssignmentResult assignGroup() {
        return groups.ensureGroupIsAssigned(enterpriseApps.findOrCreate());
    }

    @DeleteMapping("/api/entra/cleanup")
    CleanupSummary cleanUp() {
        return cleanup.cleanUp();
    }
}
