package com.adrian.entrascimsetup.scim;

import static org.assertj.core.api.Assertions.assertThat;

import com.adrian.entrascimsetup.scim.ScimTokenService.GeneratedToken;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class ScimTokenServiceTest {

    private static final Instant NOW = Instant.parse("2026-01-01T12:00:00Z");

    private final ScimTokenService service = new ScimTokenService(Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void withoutATokenNothingIsValid() {
        assertThat(service.hasActiveToken()).isFalse();
        assertThat(service.getTokenMetadata().configured()).isFalse();
        assertThat(service.isValid("anything")).isFalse();
        assertThat(service.isValid("")).isFalse();
        assertThat(service.isValid(null)).isFalse();
    }

    @Test
    void acceptsOnlyTheExactActiveToken() {
        String token = service.generateAndActivate().token();

        assertThat(service.isValid(token)).isTrue();
        assertThat(service.isValid(token + "x")).isFalse();
        assertThat(service.isValid(token.substring(1))).isFalse();
        assertThat(service.isValid(" ")).isFalse();
        assertThat(service.isValid(null)).isFalse();
    }

    @Test
    void aNewTokenReplacesTheOldOne() {
        String old = service.generateAndActivate().token();
        String current = service.generateAndActivate().token();

        assertThat(current).isNotEqualTo(old);
        assertThat(service.isValid(old)).isFalse();
        assertThat(service.isValid(current)).isTrue();
    }

    @Test
    void tokenHas32RandomBytesAndNoPadding() {
        String token = service.generateAndActivate().token();

        assertThat(token).matches("[A-Za-z0-9_-]{43}");
        assertThat(Base64.getUrlDecoder().decode(token)).hasSize(32);
    }

    @Test
    void metadataAndToStringNeverRevealTheToken() {
        GeneratedToken generated = service.generateAndActivate();

        assertThat(service.getTokenMetadata().configured()).isTrue();
        assertThat(service.getTokenMetadata().createdAt()).isEqualTo(NOW);
        assertThat(service.getTokenMetadata().fingerprint()).isEqualTo(generated.fingerprint()).hasSize(8);
        assertThat(service.getTokenMetadata().toString()).doesNotContain(generated.token());
        assertThat(generated.toString()).doesNotContain(generated.token()).contains("****");
        assertThat(generated.token()).doesNotContain(generated.fingerprint());
    }
}
