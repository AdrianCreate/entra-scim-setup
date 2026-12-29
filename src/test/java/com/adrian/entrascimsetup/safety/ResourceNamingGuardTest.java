package com.adrian.entrascimsetup.safety;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.adrian.entrascimsetup.config.AppProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class ResourceNamingGuardTest {

    private final ResourceNamingGuard guard = new ResourceNamingGuard(new AppProperties("adrian-"));

    @ParameterizedTest
    @ValueSource(strings = {"adrian-scim-app", "adrian-scim-group", "adrian-test-user", "adrian-My App 2"})
    void allowsPrefixedNamesUnchanged(String name) {
        assertThat(guard.requireAllowed(name)).isEqualTo(name);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   ", "\t\n"})
    void rejectsMissingNames(String name) {
        assertThatThrownBy(() -> guard.requireAllowed(name))
                .isInstanceOf(UnsafeResourceNameException.class)
                .hasMessageContaining("missing");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "scim-app",
            "All Company",
            "adrian",
            "adrianscim-app",
            "adrian_scim-app",
            "my-adrian-scim-app",
            "Adrian-scim-app",
            "ADRIAN-scim-app",
            " adrian-scim-app",
            "\tadrian-scim-app",
            "adrian -scim-app",
            "adrian\u2011scim-app" // non-breaking hyphen, looks the same as "-"
    })
    void rejectsNamesWithoutTheExactPrefix(String name) {
        assertThatThrownBy(() -> guard.requireAllowed(name))
                .isInstanceOf(UnsafeResourceNameException.class)
                .hasMessageContaining("must start with 'adrian-'")
                .hasMessageContaining(name);
    }

    @ParameterizedTest
    @ValueSource(strings = {"adrian-", "adrian-  "})
    void rejectsPrefixWithNothingAfterIt(String name) {
        assertThatThrownBy(() -> guard.requireAllowed(name))
                .isInstanceOf(UnsafeResourceNameException.class)
                .hasMessageContaining("nothing after the prefix");
    }

    @ParameterizedTest
    @CsvSource(ignoreLeadingAndTrailingWhitespace = false, value = {
            "scim-app,adrian-scim-app",
            "scim-group,adrian-scim-group",
            "adrian-scim-app,adrian-scim-app",
            "Adrian-scim-app,adrian-scim-app",
            "  scim-app  ,adrian-scim-app",
            "  adrian-scim-app  ,adrian-scim-app",
            "adrianscim,adrian-adrianscim"
    })
    void buildsNamesWithExactlyOnePrefix(String input, String expected) {
        assertThat(guard.prefixed(input)).isEqualTo(expected);
    }

    @Test
    void buildingANameTwiceChangesNothing() {
        String once = guard.prefixed("scim-app");

        assertThat(guard.prefixed(once)).isEqualTo(once);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   ", "adrian-", " ADRIAN- "})
    void refusesToBuildANameFromNothing(String input) {
        assertThatThrownBy(() -> guard.prefixed(input)).isInstanceOf(UnsafeResourceNameException.class);
    }

    @Test
    void usesTheConfiguredPrefix() {
        ResourceNamingGuard narrower = new ResourceNamingGuard(new AppProperties("adrian-dev-"));

        assertThat(narrower.prefixed("scim-app")).isEqualTo("adrian-dev-scim-app");
        assertThatThrownBy(() -> narrower.requireAllowed("adrian-scim-app"))
                .isInstanceOf(UnsafeResourceNameException.class);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " ", "a", "test-", "Adrian-"})
    void cannotBeCreatedWithAnUnsafePrefix(String prefix) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new ResourceNamingGuard(new AppProperties(prefix)));
    }
}
