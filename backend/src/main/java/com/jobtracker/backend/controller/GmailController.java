package com.jobtracker.backend.controller;

import com.jobtracker.backend.api.response.ApiResponse;
import com.jobtracker.backend.gmail.GmailService;
import com.jobtracker.backend.scheduler.GmailScheduler;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;


@RestController
@RequestMapping("/api/gmail")
@RequiredArgsConstructor
@CrossOrigin(origins = "*")
public class GmailController {

    private final GmailService gmailService;
    private final GmailScheduler gmailScheduler;

    @GetMapping("/status")
    public ResponseEntity<ApiResponse<GmailStatusResponse>> getStatus() {
        return ResponseEntity.ok(ApiResponse.success(GmailStatusResponse.from(gmailService, gmailScheduler)));
    }

    /** Starts a scan in the background and returns immediately; poll /status for the result. */
    @PostMapping("/sync")
    public ResponseEntity<ApiResponse<Void>> sync() {
        boolean started = gmailScheduler.triggerScanAsync();
        return ResponseEntity.accepted().body(ApiResponse.success(
                started ? "Scan started" : "A scan is already running", null));
    }

    @PostMapping("/disconnect")
    public ResponseEntity<ApiResponse<Void>> disconnect() {
        gmailService.disconnect();
        return ResponseEntity.ok(ApiResponse.success("Gmail disconnected", null));
    }
}