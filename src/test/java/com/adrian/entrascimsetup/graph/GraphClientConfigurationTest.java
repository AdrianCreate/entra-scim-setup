package com.adrian.entrascimsetup.graph;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.adrian.entrascimsetup.config.GraphProperties;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * MockRestServiceServer replaces the real HTTP layer, so timeouts and redirects are checked here
 * against a small server on this machine. Nothing leaves the computer.
 */
class GraphClientConfigurationTest {

    private final CountDownLatch testFinished = new CountDownLatch(1);
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private HttpServer server;
    private MicrosoftGraphClient client;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(executor);
        server.start();
        client = clientFor("http://127.0.0.1:" + server.getAddress().getPort(), Duration.ofMillis(300));
    }

    @AfterEach
    void stopServer() {
        testFinished.countDown();
        server.stop(0);
        executor.shutdownNow();
    }

    @Test
    void slowResponsesTimeOutAsTransientInfra() {
        server.createContext("/slow", exchange -> {
            try {
                testFinished.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });

        GraphApiException e = catchThrowableOfType(GraphApiException.class, () -> client.get("/slow", Map.class));

        assertThat(e.getCategory()).isEqualTo(GraphErrorCategory.TRANSIENT_INFRA);
        assertThat(e.getContext().httpStatus()).isNull();
    }

    @Test
    void refusedConnectionsAreTransientInfra() {
        server.stop(0);

        GraphApiException e = catchThrowableOfType(GraphApiException.class, () -> client.get("/x", Map.class));

        assertThat(e.getCategory()).isEqualTo(GraphErrorCategory.TRANSIENT_INFRA);
    }

    /** Some Java HTTP clients throw on a 401 without a WWW-Authenticate header, which would hide the status. */
    @Test
    void bare401KeepsItsStatus() {
        server.createContext("/bare", exchange -> {
            exchange.sendResponseHeaders(401, -1);
            exchange.close();
        });

        GraphApiException e = catchThrowableOfType(GraphApiException.class,
                () -> clientFor("http://127.0.0.1:" + server.getAddress().getPort(), Duration.ofSeconds(10))
                        .patch("/bare", Map.of("x", 1)));

        assertThat(e.getContext().httpStatus()).isEqualTo(401);
        assertThat(e.getCategory()).isEqualTo(GraphErrorCategory.TRANSIENT_PROPAGATION);
    }

    @Test
    void redirectsAreNotFollowed() {
        AtomicInteger followed = new AtomicInteger();
        server.createContext("/elsewhere", exchange -> {
            followed.incrementAndGet();
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().set("Location", "/elsewhere");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });

        GraphApiException e = catchThrowableOfType(GraphApiException.class,
                () -> clientFor("http://127.0.0.1:" + server.getAddress().getPort(), Duration.ofSeconds(10))
                        .get("/redirect", Map.class));

        assertThat(e.getContext().httpStatus()).isEqualTo(302);
        assertThat(followed).hasValue(0);
    }

    /** Graph answers 411 if the length is missing, which happens with HTTP/2 (docs/ai-mistakes-log.md). */
    @Test
    void requestsWithoutABodyStateTheirLengthAndNeverUseHttp2() {
        Map<String, String> received = new ConcurrentHashMap<>();
        server.createContext("/start", exchange -> {
            exchange.getRequestHeaders().forEach((name, values) -> received.put(name, values.getFirst()));
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });

        clientFor("http://127.0.0.1:" + server.getAddress().getPort(), Duration.ofSeconds(10))
                .post("/start", null, Void.class);

        assertThat(received).containsEntry("Content-length", "0");
        assertThat(received).as("no attempt to switch to HTTP/2").doesNotContainKey("Upgrade");
    }

    private static MicrosoftGraphClient clientFor(String baseUrl, Duration readTimeout) {
        JsonMapper jsonMapper = new JsonMapper();
        return new MicrosoftGraphClient(
                GraphClientConfiguration.createRestClient(Duration.ofSeconds(2), readTimeout),
                new GraphProperties(baseUrl), () -> "fake-access-token",
                new GraphErrorClassifier(jsonMapper, Clock.systemUTC()), jsonMapper);
    }
}
