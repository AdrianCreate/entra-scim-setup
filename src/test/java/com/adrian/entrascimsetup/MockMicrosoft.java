package com.adrian.entrascimsetup;

import com.adrian.entrascimsetup.auth.SignedInToken;
import com.adrian.entrascimsetup.retry.Sleeper;
import java.time.Instant;
import java.util.List;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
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

    /** MockMvc requests look like those of our own page. BrowserSecurityFilterTest covers the others. */
    @Bean
    MockMvcBuilderCustomizer likeOurOwnPage() {
        return mvc -> mvc.defaultRequest(MockMvcRequestBuilders.get("/").header("X-Requested-With", "fetch"));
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
