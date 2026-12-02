package com.jobtracker.backend.ai;

/**
 * Ollama could not produce an answer (not running, disabled, timed out, model missing).
 * Distinct from Ollama answering "this is not a job email".
 */
public class OllamaUnavailableException extends RuntimeException {
    public OllamaUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
