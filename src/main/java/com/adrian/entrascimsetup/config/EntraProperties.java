package com.adrian.entrascimsetup.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Sign-in settings for the app registration we use to call Microsoft Graph.
 *
 * <p>Keep {@code @NotBlank} as the only constraint on {@code clientSecret}: Spring Boot prints
 * rejected values at startup, so a format check could print a real secret.
 *
 * @param tenantId             one specific tenant. The shared names ("common" etc.) are refused, because
 *                             they would let someone sign in to, and later change, a different tenant.
 * @param loginBaseUrl         Microsoft sign-in host; https because the client secret is sent to it
 * @param scopes               delegated Graph permissions to ask for
 * @param nonGalleryTemplateId Microsoft's public ID of the template for custom enterprise apps
 */
@Validated
@ConfigurationProperties("entra")
public record EntraProperties(
        @NotBlank(message = "ENTRA_TENANT_ID must be set")
        @Pattern(regexp = "(?i)(?!(common|organizations|consumers)$).*",
                message = "ENTRA_TENANT_ID must be one specific tenant, not common/organizations/consumers")
        String tenantId,

        @NotBlank(message = "ENTRA_CLIENT_ID must be set")
        String clientId,

        @NotBlank(message = "ENTRA_CLIENT_SECRET must be set")
        String clientSecret,

        @NotBlank(message = "ENTRA_REDIRECT_URI must be set")
        @Pattern(regexp = "https://.+|http://localhost(:\\d+)?(/.*)?",
                message = "ENTRA_REDIRECT_URI must use https (http is allowed for localhost only)")
        String redirectUri,

        @NotBlank(message = "entra.login-base-url must be set")
        @Pattern(regexp = "https://.+", message = "entra.login-base-url must be an https URL")
        String loginBaseUrl,

        @NotEmpty(message = "entra.scopes must not be empty")
        List<String> scopes,

        @NotBlank(message = "entra.non-gallery-template-id must be set")
        String nonGalleryTemplateId) {

    /** Replaces the generated record toString, which would include the client secret. */
    @Override
    public String toString() {
        return "EntraProperties[tenantId=" + tenantId + ", clientId=" + clientId
                + ", clientSecret=****, redirectUri=" + redirectUri + ", loginBaseUrl=" + loginBaseUrl
                + ", scopes=" + scopes + ", nonGalleryTemplateId=" + nonGalleryTemplateId + "]";
    }
}
