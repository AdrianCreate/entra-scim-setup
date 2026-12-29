package com.adrian.entrascimsetup.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * @param resourcePrefix prefix every Entra resource we touch must have. It can be narrowed
 *                       (e.g. {@code adrian-dev-}) but never loosened, because the tenant is shared.
 */
@Validated
@ConfigurationProperties("app")
public record AppProperties(
        @NotBlank(message = "APP_RESOURCE_PREFIX must not be blank")
        @Pattern(regexp = REQUIRED_PREFIX + "([a-z0-9]+-)*",
                message = "APP_RESOURCE_PREFIX must be 'adrian-' or a narrower prefix such as 'adrian-dev-'")
        @DefaultValue(REQUIRED_PREFIX)
        String resourcePrefix) {

    public static final String REQUIRED_PREFIX = "adrian-";
}
