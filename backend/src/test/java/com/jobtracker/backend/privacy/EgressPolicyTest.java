package com.jobtracker.backend.privacy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EgressPolicyTest {

    private final EgressPolicy policy = new EgressPolicy("http://host.docker.internal:11434", false);

    @ParameterizedTest
    @ValueSource(strings = {
            "https://gmail.googleapis.com/gmail/v1/users/me/profile",
            "https://oauth2.googleapis.com/token",
            "https://OAUTH2.GOOGLEAPIS.COM/revoke",                    // host names are case-insensitive
            "https://gmail.googleapis.com:443/gmail/v1/users/me/messages",
            "http://host.docker.internal:11434/api/generate",         // the configured Ollama
    })
    void allowsGoogleApisAndTheConfiguredOllama(String url) {
        assertThat(policy.isAllowed(URI.create(url))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://example.com/collect",
            "https://gmail.googleapis.com.evil.com/",                 // lookalike domain
            "https://gmail.googleapis.com@evil.com/",                 // the real host here is evil.com
            "https://evil.com/?next=https://gmail.googleapis.com/",   // allowed host only in the query
            "http://gmail.googleapis.com/gmail/v1/users/me/profile",  // Google without encryption
            "https://gmail.googleapis.com:8443/",                     // unexpected port
            "https://accounts.google.com/o/oauth2/auth",              // browser-only, not used by the backend
            "https://www.googleapis.com/",                            // not needed, so not allowed
            "http://host.docker.internal:8080/",                      // Ollama host, wrong port
            "https://host.docker.internal:11434/",                    // Ollama host, wrong scheme
            "http://localhost:11434/api/generate",                    // a different local server
            "file:///etc/passwd",
    })
    void blocksEverythingElse(String url) {
        assertThat(policy.isAllowed(URI.create(url))).isFalse();
    }

    @Test
    void checkThrowsForBlockedUrls() {
        assertThatThrownBy(() -> policy.check(URI.create("https://example.com/")))
                .isInstanceOf(BlockedEgressException.class)
                .hasMessageContaining("example.com");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "localhost", "LOCALHOST", "host.docker.internal", "ollama", "my-mac.local",
            "127.0.0.1", "10.0.0.5", "172.16.3.4", "192.168.1.20", "169.254.1.1",
            "[::1]", "[fd12:3456::1]",
    })
    void localAddresses(String host) {
        assertThat(EgressPolicy.isLocalHost(host)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "example.com", "ollama.example.com", "8.8.8.8", "172.32.0.1", "999.1.1.1",
            "[2001:4860:4860::8888]", "localhost.evil.com", "127.0.0.1.nip.io",
    })
    void remoteAddresses(String host) {
        assertThat(EgressPolicy.isLocalHost(host)).isFalse();
    }

    @Test
    void refusesToStartWithARemoteOllama() {
        assertThatThrownBy(() -> new EgressPolicy("https://ollama.example.com", false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ollama.example.com")
                .hasMessageContaining("Email contents would leave this machine");
    }

    @Test
    void remoteOllamaWorksOnlyWhenExplicitlyAllowed() {
        EgressPolicy allowed = new EgressPolicy("https://ollama.example.com", true);

        assertThat(allowed.isAllowed(URI.create("https://ollama.example.com/api/generate"))).isTrue();
        assertThat(allowed.isAllowed(URI.create("https://other.example.com/"))).isFalse();
    }

    @Test
    void rejectsAnOllamaUrlThatIsNotHttp() {
        assertThatThrownBy(() -> new EgressPolicy("ftp://localhost:11434", false))
                .isInstanceOf(IllegalStateException.class);
    }
}
