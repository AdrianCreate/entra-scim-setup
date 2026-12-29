package com.adrian.entrascimsetup.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PendingSignInTest {

    /** Example values from the PKCE standard, RFC 7636 appendix B. */
    @Test
    void calculatesTheS256ChallengeAsInTheStandard() {
        PendingSignIn pending = new PendingSignIn("state", "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk");

        assertThat(pending.codeChallenge()).isEqualTo("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM");
    }

    @Test
    void valuesAreLongRandomAndNotPrinted() {
        PendingSignIn first = PendingSignIn.create();
        PendingSignIn second = PendingSignIn.create();

        assertThat(first.state()).hasSize(43).isNotEqualTo(second.state()).isNotEqualTo(first.codeVerifier());
        assertThat(first.codeVerifier()).hasSize(43).isNotEqualTo(second.codeVerifier());
        assertThat(first.toString()).doesNotContain(first.state(), first.codeVerifier());
    }
}
