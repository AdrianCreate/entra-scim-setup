package com.adrian.entrascimsetup.setup;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/** The app does not even start with a plain http address, so the preflight check is for ones like this. */
@TestPropertySource(properties = "scim.public-base-url=https://localhost:8443")
class SetupRunWithUnreachableAddressTest extends SetupRunTestBase {

    @Test
    void stopsBeforeAnyGraphCallAndStillExplainsTheWholeManualSetup() throws Exception {
        postAsAdmin(RUN);

        getAsAdmin(LATEST)
                .andExpect(jsonPath("$.overallStatus").value("FAILED"))
                .andExpect(jsonPath("$.canResume").value(true))
                .andExpect(jsonPath("$.steps[0].status").value("FAILED"))
                .andExpect(jsonPath("$.steps[0].diagnostic.errorCode").value("invalid_public_url"))
                .andExpect(jsonPath("$.steps[1].status").value("SKIPPED"))
                .andExpect(jsonPath("$.steps[2].status").value("SKIPPED"))
                .andExpect(jsonPath("$.steps[3].status").value("SKIPPED"))
                .andExpect(jsonPath("$.manualFallback.scimEndpointUrl").value("https://localhost:8443/scim/v2"))
                .andExpect(jsonPath("$.manualFallback.remainingManualSteps", hasSize(8)))
                .andExpect(jsonPath("$.manualFallback.remainingManualSteps[0]")
                        .value(containsString("Set SCIM_PUBLIC_BASE_URL")));
    }
}
