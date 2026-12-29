package com.adrian.entrascimsetup.graph;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
class GraphClientConfiguration {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(30); // some Graph responses are very large

    /** Used for Graph and for Microsoft sign-in: both need timeouts and must not follow redirects. */
    @Bean
    RestClient graphRestClient() {
        return createRestClient(CONNECT_TIMEOUT, READ_TIMEOUT);
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    static RestClient createRestClient(Duration connectTimeout, Duration readTimeout) {
        // Never follow redirects, so the access token is only ever sent to the configured Graph host.
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(readTimeout);
        return RestClient.builder().requestFactory(requestFactory).build();
    }
}
