package com.adrian.entrascimsetup.setup;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** Runs single setup steps. These change the tenant. */
@RestController
class SetupController {

    private final EnterpriseAppService enterpriseApps;
    private final TenantCleanupService cleanup;

    SetupController(EnterpriseAppService enterpriseApps, TenantCleanupService cleanup) {
        this.enterpriseApps = enterpriseApps;
        this.cleanup = cleanup;
    }

    @PostMapping("/api/entra/steps/app")
    EnterpriseAppResult findOrCreateApp() {
        return enterpriseApps.findOrCreate();
    }

    @DeleteMapping("/api/entra/cleanup")
    CleanupSummary cleanUp() {
        return cleanup.cleanUp();
    }
}
