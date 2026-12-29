package com.adrian.entrascimsetup;

import com.adrian.entrascimsetup.retry.Sleeper;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** Replaces the only HTTP client in the app, so tests cannot reach Microsoft, and never really sleeps. */
@TestConfiguration
public class MockMicrosoft {

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server =
            MockRestServiceServer.bindTo(builder).ignoreExpectOrder(true).build();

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
