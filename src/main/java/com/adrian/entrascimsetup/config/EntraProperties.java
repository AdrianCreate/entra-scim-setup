package com.adrian.entrascimsetup.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Sign-in settings for the app registration we use to call Microsoft Graph.
 *
 * <p>Keep {@code @NotBlank} as the only constraint on {@code clientSecret}: Spring Boot prints
 * rejected values at startup, so a format check could print a real secret.
 */
@Validated
@ConfigurationProperties("entra")
public record EntraProperties(
        @NotBlank(message = "ENTRA_TENANT_ID must be set")
        String tenantId,

        @NotBlank(message = "ENTRA_CLIENT_ID must be set")
        String clientId,

        @NotBlank(message = "ENTRA_CLIENT_SECRET must be set")
        String clientSecret,

        @NotBlank(message = "ENTRA_REDIRECT_URI must be set")
        @Pattern(regexp = "https://.+|http://localhost(:\\d+)?(/.*)?",
                message = "ENTRA_REDIRECT_URI must use https (http is allowed for localhost only)")
        String redirectUri) {

    /** Replaces the generated record toString, which would include the client secret. */
    @Override
    public String toString() {
        return "EntraProperties[tenantId=" + tenantId + ", clientId=" + clientId
                + ", clientSecret=****, redirectUri=" + redirectUri + "]";
    }
}
