package com.adrian.entrascimsetup.setup;

import static org.assertj.core.api.Assertions.assertThat;

import com.adrian.entrascimsetup.auth.NotSignedInException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class StepDiagnosticTest {

    @Test
    void theTextOfAnUnexpectedErrorIsNotShown() {
        StepDiagnostic diagnostic = StepDiagnostic.of(new IllegalStateException("contains a secret"));

        assertThat(diagnostic.errorCode()).isEqualTo("unexpected_error");
        assertThat(diagnostic.message()).contains("IllegalStateException").doesNotContain("secret");
    }

    @Test
    void anExpiredSignInSaysWhatToDo() {
        StepDiagnostic diagnostic = StepDiagnostic.of(new NotSignedInException());

        assertThat(diagnostic.graphErrorCode()).isEqualTo("NotSignedIn");
        assertThat(diagnostic.message()).contains("/auth/login");
        assertThat(diagnostic.retryable()).isFalse();
    }

    @Test
    void ourOwnErrorsWorkWithoutAGraphError() {
        StepDiagnostic diagnostic = StepDiagnostic.of(
                new SetupStepException(HttpStatus.CONFLICT, "duplicate_apps", "Found 2", null));

        assertThat(diagnostic.errorCode()).isEqualTo("duplicate_apps");
        assertThat(diagnostic.message()).isEqualTo("Found 2");
        assertThat(diagnostic.httpStatus()).isNull();
    }
}
