package com.adrian.entrascimsetup;

import static org.assertj.core.api.Assertions.assertThat;

import com.adrian.entrascimsetup.safety.ResourceNamingGuard;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

// Every value is set here, so a developer's real .env cannot influence the test.
@SpringBootTest(properties = {
        "app.resource-prefix=adrian-",
        "entra.tenant-id=test-tenant",
        "entra.client-id=test-client",
        "entra.client-secret=test-secret",
        "entra.redirect-uri=http://localhost:8080/auth/callback",
        "graph.base-url=https://graph.invalid/v1.0",
        "scim.public-base-url=https://scim.invalid",
        "scim.target-domain="
})
class EntraScimSetupApplicationTests {

    @Autowired
    private ResourceNamingGuard guard;

    @Test
    void contextLoadsWithWorkingGuard() {
        assertThat(guard.prefixed("scim-app")).isEqualTo("adrian-scim-app");
    }

}
