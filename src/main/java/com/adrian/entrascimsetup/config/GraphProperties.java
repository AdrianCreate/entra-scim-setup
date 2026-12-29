package com.adrian.entrascimsetup.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param baseUrl Microsoft Graph root. Must be https because access tokens are sent to it.
 */
@Validated
@ConfigurationProperties("graph")
public record GraphProperties(
        @NotBlank(message = "GRAPH_BASE_URL must be set")
        @Pattern(regexp = "https://.+", message = "GRAPH_BASE_URL must be an https URL")
        String baseUrl) {
}
