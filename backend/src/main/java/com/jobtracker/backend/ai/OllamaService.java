package com.jobtracker.backend.ai;

import com.jobtracker.backend.privacy.EgressCheckedHttp;
import com.jobtracker.backend.privacy.EgressPolicy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.util.Map;

@Service
@Slf4j
public class OllamaService {

    private final RestTemplate restTemplate;

    @Value("${ollama.base-url}")
    private String baseUrl;

    @Value("${ollama.model}")
    private String model;

    @Value("${ollama.enabled}")
    private boolean enabled;

    public OllamaService(EgressPolicy egressPolicy,
                         @Value("${ollama.timeout-seconds:90}") int timeoutSeconds) {
        // Email contents go to Ollama, so every request is checked against the privacy
        // allowlist (only the configured, local Ollama server is allowed).
        this.restTemplate = EgressCheckedHttp.restTemplate(
                egressPolicy, Duration.ofSeconds(5), Duration.ofSeconds(timeoutSeconds));
    }

    public String getModel() {
        return model;
    }

    /** Lenient variant for the interactive AI endpoints: returns null on any failure. */
    public String generate(String prompt) {
        try {
            return generateOrThrow(prompt);
        } catch (OllamaUnavailableException e) {
            log.error("Ollama call failed: {}", e.getMessage());
            return null;
        }
    }

    /**
     * @throws OllamaUnavailableException if Ollama is disabled, unreachable, times out or
     *         returns no answer. Callers that must not lose work (the Gmail scan) rely on this.
     */
    public String generateOrThrow(String prompt) {
        if (!enabled)
            throw new OllamaUnavailableException("Ollama is disabled (ollama.enabled=false)", null);

        try {
            Map<String, Object> request = Map.of(
                    "model", model,
                    "prompt", prompt,
                    "stream", false,
                    "format", "json");

            Map response = restTemplate.postForObject(
                    baseUrl + "/api/generate", request, Map.class);

            if (response != null && response.get("response") instanceof String text) {
                return text;
            }
        } catch (Exception e) {
            throw new OllamaUnavailableException(
                    "Ollama call failed (model " + model + "): " + e.getMessage(), e);
        }
        throw new OllamaUnavailableException("Ollama returned no response (model " + model + ")", null);
    }

    public boolean isAvailable() {
        try {
            restTemplate.getForObject(baseUrl + "/api/tags", Map.class);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}