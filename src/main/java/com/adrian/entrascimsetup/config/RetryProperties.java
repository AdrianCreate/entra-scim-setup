package com.adrian.entrascimsetup.config;

import com.adrian.entrascimsetup.retry.RetryPolicy;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param standard   for ordinary Graph calls
 * @param postCreate for calls to an object we have just created, which may need longer to appear
 */
@ConfigurationProperties("retry")
public record RetryProperties(@DefaultValue RetryPolicy standard, @DefaultValue RetryPolicy postCreate) {
}
