package com.adrian.entrascimsetup;

import com.adrian.entrascimsetup.auth.SignedInToken;
import com.adrian.entrascimsetup.retry.Sleeper;
import java.time.Instant;
import java.util.List;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** Replaces the only HTTP client in the app, so tests cannot reach Microsoft, and never really sleeps. */
@TestConfiguration
public class MockMicrosoft {

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server =
            MockRestServiceServer.bindTo(builder).ignoreExpectOrder(true).build();

    /** A browser session in which an admin is signed in. */
    public static MockHttpSession signedInSession() {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(SignedInToken.class.getName(),
                new SignedInToken("fake-access-token", Instant.now().plusSeconds(3600), List.of()));
        return session;
    }

    @Bean
    MockRestServiceServer mockMicrosoftServer() {
        return server;
    }

    @Bean
    @Primary
    RestClient mockRestClient() {
        return builder.build();
    }

    @Bean
    @Primary
    Sleeper noSleep() {
        return duration -> { };
    }
}
