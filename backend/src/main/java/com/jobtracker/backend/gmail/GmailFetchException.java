package com.jobtracker.backend.gmail;

/**
 * Thrown when Gmail can't be read (network error, Google outage, rejected token, ...).
 * Distinct from "no matching emails", which is a successful empty result.
 */
public class GmailFetchException extends RuntimeException {
    public GmailFetchException(String message, Throwable cause) {
        super(message, cause);
    }
}
