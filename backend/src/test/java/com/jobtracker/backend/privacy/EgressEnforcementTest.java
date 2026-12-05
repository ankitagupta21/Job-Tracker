package com.jobtracker.backend.privacy;

import com.google.api.client.http.GenericUrl;
import com.jobtracker.backend.ai.OllamaService;
import com.jobtracker.backend.gmail.GmailService;
import com.jobtracker.backend.gmail.GmailServiceAccess;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The real HTTP clients used by the app enforce the allowlist before connecting.
 * Two local servers: "ollama" is the configured (allowed) Ollama; "other" is not allowed
 * and must never receive a request.
 */
class EgressEnforcementTest {

    private TestServer ollama;
    private TestServer other;
    private EgressPolicy policy;

    @BeforeEach
    void startServers() throws IOException {
        ollama = new TestServer();
        other = new TestServer();
        policy = new EgressPolicy(ollama.url(), false);
    }

    @AfterEach
    void stopServers() {
        ollama.stop();
        other.stop();
    }

    @Test
    void ollamaServiceReachesTheConfiguredOllama() {
        OllamaService service = new OllamaService(policy, 5);
        ReflectionTestUtils.setField(service, "baseUrl", ollama.url());

        assertThat(service.isAvailable()).isTrue();
        assertThat(ollama.requests.get()).isEqualTo(1);
    }

    @Test
    void ollamaServiceCannotReachAnyOtherServer() {
        // Simulates a bug or a changed setting after startup: the request must be blocked.
        OllamaService service = new OllamaService(policy, 5);
        ReflectionTestUtils.setField(service, "baseUrl", other.url());
        ReflectionTestUtils.setField(service, "enabled", true);
        ReflectionTestUtils.setField(service, "model", "test");

        assertThat(service.isAvailable()).isFalse();
        assertThatThrownBy(() -> service.generateOrThrow("email contents"))
                .hasRootCauseInstanceOf(BlockedEgressException.class);
        assertThat(other.requests.get()).isZero(); // nothing was sent
    }

    @Test
    void gmailServiceTransportBlocksNonGoogleServers() throws Exception {
        GmailService gmail = new GmailService(policy);
        var transport = GmailServiceAccess.transport(gmail);

        assertThatThrownBy(() -> transport.createRequestFactory()
                .buildGetRequest(new GenericUrl(other.url() + "/collect")).execute())
                .isInstanceOf(BlockedEgressException.class);
        assertThat(other.requests.get()).isZero();
    }

    @Test
    void gmailServiceTransportStillWorksForAllowedServers() throws Exception {
        // Google can't be called from a test, so the allowed (local Ollama) server stands in
        // to show that the checked transport does send allowed requests.
        GmailService gmail = new GmailService(policy);
        var transport = GmailServiceAccess.transport(gmail);

        int status = transport.createRequestFactory()
                .buildGetRequest(new GenericUrl(ollama.url() + "/api/tags")).execute().getStatusCode();

        assertThat(status).isEqualTo(200);
        assertThat(ollama.requests.get()).isEqualTo(1);
    }

    /** A tiny HTTP server on 127.0.0.1 that counts requests. */
    static final class TestServer {
        final AtomicInteger requests = new AtomicInteger();
        private final HttpServer server;

        TestServer() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                requests.incrementAndGet();
                byte[] body = "{\"models\":[]}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json"); // like real Ollama
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
        }

        String url() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        void stop() {
            server.stop(0);
        }
    }
}
