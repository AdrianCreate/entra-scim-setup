package com.adrian.entrascimsetup.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param publicBaseUrl public https address where Entra can reach our SCIM receiver (e.g. a tunnel).
 *                      Required, because the manual fallback must always be able to show it.
 * @param targetDomain  optional bare domain name; may be blank
 */
@Validated
@ConfigurationProperties("scim")
public record ScimProperties(
        @NotBlank(message = "SCIM_PUBLIC_BASE_URL must be set")
        @Pattern(regexp = "https://.+", message = "SCIM_PUBLIC_BASE_URL must be an https URL")
        String publicBaseUrl,

        @Pattern(regexp = "|[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+",
                message = "SCIM_TARGET_DOMAIN must be a bare domain such as example.com")
        String targetDomain) {
}
