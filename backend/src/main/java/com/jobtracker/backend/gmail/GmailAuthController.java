package com.jobtracker.backend.gmail;

import com.jobtracker.backend.controller.GmailStatusResponse;
import com.jobtracker.backend.scheduler.GmailScheduler;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;

@RestController
@RequiredArgsConstructor
@Slf4j
@CrossOrigin(origins = "*")
public class GmailAuthController {

    private final GmailService gmailService;
    private final GmailScheduler gmailScheduler;

    @Value("${gmail.redirect-uri}")
    private String redirectUri;

    @Value("${frontend.base-url}")
    private String frontendBaseUrl;

    @GetMapping("/auth/gmail")
    public ResponseEntity<Void> authorize() {
        if (!gmailService.isConfigured()) {
            log.warn("Gmail credentials.json not found. See the README section 'Connect Gmail'.");
            return redirectTo(frontendBaseUrl + "/settings?gmail=no_credentials");
        }
        try {
            String authorizationUrl = gmailService.getAuthorizationUrl(redirectUri);
            return ResponseEntity.status(HttpStatus.FOUND)
                    .header(HttpHeaders.LOCATION, authorizationUrl)
                    .build();
        } catch (Exception e) {
            log.error("Failed to build Gmail authorization URL", e);
            return ResponseEntity.status(HttpStatus.FOUND)
                    .header(HttpHeaders.LOCATION, frontendBaseUrl + "/settings?gmail=error")
                    .build();
        }
    }

    @GetMapping("/auth/gmail/callback")
    public ResponseEntity<Void> callback(
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String error) {

        if (error != null || code == null) {
            log.warn("Gmail OAuth callback returned an error: {}", error);
            return redirectTo(frontendBaseUrl + "/settings?gmail=error");
        }

        try {
            gmailService.exchangeCodeForToken(code, redirectUri);
            gmailScheduler.triggerScanAsync(); // pick up existing emails right away
            return redirectTo(frontendBaseUrl + "/settings?gmail=connected");
        } catch (Exception e) {
            log.error("Gmail OAuth token exchange failed", e);
            return redirectTo(frontendBaseUrl + "/settings?gmail=error");
        }
    }

    @GetMapping("/auth/gmail/status")
    public ResponseEntity<GmailStatusResponse> status() {
        return ResponseEntity.ok(GmailStatusResponse.from(gmailService, gmailScheduler));
    }

    @PostMapping("/auth/gmail/disconnect")
    public ResponseEntity<GmailStatusResponse> disconnect() {
        gmailService.disconnect();
        return ResponseEntity.ok(GmailStatusResponse.from(gmailService, gmailScheduler));
    }

    private ResponseEntity<Void> redirectTo(String location) {
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create(location))
                .build();
    }
}