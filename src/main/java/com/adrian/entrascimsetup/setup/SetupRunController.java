package com.adrian.entrascimsetup.setup;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The one-click setup. Like everything under /api, it needs a sign-in. */
@RestController
@RequestMapping("/api/entra/setup")
class SetupRunController {

    private final ScimSetupOrchestrator orchestrator;

    SetupRunController(ScimSetupOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
    }

    /** Also continues after a failure. Shows the SCIM token this one time. */
    @PostMapping("/run")
    ResponseEntity<SetupStartResponse> run() {
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(orchestrator.startRun());
    }

    @GetMapping("/runs/{runId}")
    SetupRunState getRun(@PathVariable String runId) {
        return orchestrator.getRun(runId);
    }

    @GetMapping("/latest")
    SetupRunState getLatest() {
        return orchestrator.getLatest();
    }

    /** Shows the new SCIM token this one time. The previous token stops working. */
    @PostMapping("/fallback-token")
    ResponseEntity<FallbackTokenResponse> createFallbackToken() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(orchestrator.generateManualFallbackToken());
    }
}
