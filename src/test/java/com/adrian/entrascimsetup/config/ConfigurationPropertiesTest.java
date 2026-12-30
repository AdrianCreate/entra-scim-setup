package com.adrian.entrascimsetup.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.adrian.entrascimsetup.retry.RetryPolicy;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.support.ResourcePropertySource;

/**
 * Binds the real application.properties from fake environment variables. The machine's own
 * environment and .env are left out, so results do not depend on who runs the tests.
 */
class ConfigurationPropertiesTest {

    private static final String FAKE_SECRET = "fake-secret-value";

    private final ApplicationContextRunner requiredOnly = new ApplicationContextRunner()
            .withInitializer(ConfigurationPropertiesTest::useOnlyApplicationProperties)
            .withUserConfiguration(TestConfig.class)
            .withPropertyValues(
                    "ENTRA_TENANT_ID=fake-tenant",
                    "ENTRA_CLIENT_ID=fake-client",
                    "ENTRA_CLIENT_SECRET=" + FAKE_SECRET,
                    "SCIM_PUBLIC_BASE_URL=https://scim.invalid");

    @Test
    void appliesDefaultsWhenOnlyRequiredVariablesAreSet() {
        requiredOnly.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(AppProperties.class).resourcePrefix()).isEqualTo("adrian-");
            assertThat(context.getBean(GraphProperties.class).baseUrl())
                    .isEqualTo("https://graph.microsoft.com/v1.0");
            assertThat(context.getBean(EntraProperties.class).redirectUri())
                    .isEqualTo("http://localhost:8080/auth/callback");
            assertThat(context.getBean(ScimProperties.class).targetDomain()).isEmpty();
            assertThat(context.getEnvironment().getProperty("server.port")).isEqualTo("8080");
        });
    }

    @Test
    void readsEveryValueFromItsEnvironmentVariable() {
        requiredOnly.withPropertyValues(
                "SERVER_PORT=9090",
                "APP_RESOURCE_PREFIX=adrian-dev-",
                "ENTRA_REDIRECT_URI=https://setup.invalid/callback",
                "GRAPH_BASE_URL=https://graph.invalid/v1.0",
                "SCIM_TARGET_DOMAIN=example.com"
        ).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getEnvironment().getProperty("server.port")).isEqualTo("9090");
            assertThat(context.getBean(AppProperties.class)).isEqualTo(new AppProperties("adrian-dev-"));
            assertThat(context.getBean(EntraProperties.class)).isEqualTo(new EntraProperties(
                    "fake-tenant", "fake-client", FAKE_SECRET, "https://setup.invalid/callback",
                    "https://login.microsoftonline.com",
                    List.of("User.Read", "Organization.Read.All", "Application.ReadWrite.All",
                            "Group.ReadWrite.All", "AppRoleAssignment.ReadWrite.All", "Synchronization.ReadWrite.All"),
                    "8adf8e6e-67b2-4cf2-a259-e3dc5476c621"));
            assertThat(context.getBean(GraphProperties.class))
                    .isEqualTo(new GraphProperties("https://graph.invalid/v1.0"));
            assertThat(context.getBean(ScimProperties.class))
                    .isEqualTo(new ScimProperties("https://scim.invalid", "example.com"));
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "APP_RESOURCE_PREFIX", "ENTRA_TENANT_ID", "ENTRA_CLIENT_ID", "ENTRA_CLIENT_SECRET",
            "ENTRA_REDIRECT_URI", "GRAPH_BASE_URL", "SCIM_PUBLIC_BASE_URL"})
    void failsStartupNamingTheBlankVariable(String variable) {
        assertStartupFailsMentioning(variable, "");
        assertStartupFailsMentioning(variable, "   ");
    }

    @ParameterizedTest
    @CsvSource({
            "APP_RESOURCE_PREFIX,a",
            "APP_RESOURCE_PREFIX,adrian",
            "APP_RESOURCE_PREFIX,Adrian-",
            "APP_RESOURCE_PREFIX,test-",
            "APP_RESOURCE_PREFIX,adrian-dev",
            "ENTRA_TENANT_ID,common",
            "ENTRA_TENANT_ID,Organizations",
            "ENTRA_REDIRECT_URI,http://example.com/callback",
            "ENTRA_REDIRECT_URI,http://localhost.example.com/callback",
            "GRAPH_BASE_URL,http://graph.microsoft.com/v1.0",
            "SCIM_PUBLIC_BASE_URL,http://scim.invalid",
            "SCIM_PUBLIC_BASE_URL,scim.invalid",
            "SCIM_TARGET_DOMAIN,https://example.com",
            "SCIM_TARGET_DOMAIN,localhost"
    })
    void failsStartupOnInvalidValues(String variable, String value) {
        assertStartupFailsMentioning(variable, value);
    }

    @Test
    void retryPoliciesHaveDefaultsAndPostCreateWaitsLonger() {
        requiredOnly.run(context -> assertThat(context.getBean(RetryProperties.class)).isEqualTo(new RetryProperties(
                new RetryPolicy(Duration.ofMillis(500), Duration.ofSeconds(5), Duration.ofSeconds(30), 6, 3, 0.2),
                new RetryPolicy(Duration.ofMillis(500), Duration.ofSeconds(5), Duration.ofSeconds(45), 12, 8, 0.2))));
    }

    @ParameterizedTest
    @CsvSource({
            "initial-delay=0s,initialDelay",
            "max-delay=100ms,maxDelay",
            "max-total-wait=0s,maxTotalWait",
            "max-attempts=0,maxAttempts",
            "max-consecutive-unknown401=0,maxConsecutiveUnknown401",
            "jitter-ratio=1,jitterRatio",
            "jitter-ratio=-0.1,jitterRatio"
    })
    void failsStartupOnInvalidRetrySettings(String setting, String field) {
        requiredOnly.withPropertyValues("retry.standard." + setting).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause().hasMessageContaining(field);
        });
    }

    @Test
    void usesDefaultPrefixWhenPropertyIsAbsent() {
        new ApplicationContextRunner().withUserConfiguration(PrefixOnlyConfig.class).run(context ->
                assertThat(context.getBean(AppProperties.class).resourcePrefix()).isEqualTo("adrian-"));
    }

    @Test
    void targetDomainMayStartWithAnAtSign() {
        requiredOnly.withPropertyValues("SCIM_TARGET_DOMAIN=@example.com").run(context ->
                assertThat(context.getBean(ScimProperties.class).targetDomain()).isEqualTo("example.com"));
    }

    @Test
    void endpointUrlAlwaysEndsWithTheScimPath() {
        for (String base : List.of("https://x.test", "https://x.test/", "https://x.test/scim/v2", "https://x.test/scim/v2/")) {
            assertThat(new ScimProperties(base, "").endpointUrl()).isEqualTo("https://x.test/scim/v2");
        }
    }

    @Test
    void neverPrintsTheClientSecret() {
        requiredOnly.run(context -> assertThat(context.getBean(EntraProperties.class).toString())
                .contains("clientSecret=****")
                .doesNotContain(FAKE_SECRET));

        requiredOnly.withPropertyValues("ENTRA_TENANT_ID=").run(context -> {
            StringWriter stackTrace = new StringWriter();
            context.getStartupFailure().printStackTrace(new PrintWriter(stackTrace));
            assertThat(stackTrace.toString()).contains("ENTRA_TENANT_ID").doesNotContain(FAKE_SECRET);
        });
    }

    @Test
    void envExampleMatchesApplicationPropertiesAndHoldsNoTenantValues() throws IOException {
        Properties example = new Properties();
        try (var reader = Files.newBufferedReader(Path.of(".env.example"))) {
            example.load(reader);
        }
        String applicationProperties = Files.readString(Path.of("src/main/resources/application.properties"));
        List<String> referenced = Pattern.compile("\\$\\{([A-Z_]+):")
                .matcher(applicationProperties).results().map(match -> match.group(1)).toList();

        assertThat(example.stringPropertyNames()).containsExactlyInAnyOrderElementsOf(referenced);
        assertThat(List.of("ENTRA_TENANT_ID", "ENTRA_CLIENT_ID", "ENTRA_CLIENT_SECRET"))
                .allSatisfy(name -> assertThat(example.getProperty(name)).isEmpty());
    }

    private void assertStartupFailsMentioning(String variable, String value) {
        requiredOnly.withPropertyValues(variable + "=" + value).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause().hasMessageContaining(variable);
        });
    }

    private static void useOnlyApplicationProperties(ConfigurableApplicationContext context) {
        MutablePropertySources sources = context.getEnvironment().getPropertySources();
        sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        try {
            sources.addLast(new ResourcePropertySource("classpath:application.properties"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Configuration
    @EnableConfigurationProperties({
            AppProperties.class, EntraProperties.class, GraphProperties.class, ScimProperties.class,
            RetryProperties.class})
    static class TestConfig {
    }

    @Configuration
    @EnableConfigurationProperties(AppProperties.class)
    static class PrefixOnlyConfig {
    }
}
