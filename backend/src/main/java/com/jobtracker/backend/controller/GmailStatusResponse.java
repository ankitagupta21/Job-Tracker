package com.jobtracker.backend.controller;

import com.jobtracker.backend.gmail.GmailService;
import com.jobtracker.backend.scheduler.GmailScheduler;

/** Gmail connection and scan status, shared by /api/gmail/status and /auth/gmail/status. */
public record GmailStatusResponse(
        boolean connected,
        String email,
        String state,
        boolean scanning,
        GmailScheduler.ScanReport lastScan) {

    public static GmailStatusResponse from(GmailService gmailService, GmailScheduler scheduler) {
        GmailService.ConnectionState state = gmailService.getConnectionState();
        boolean connected = state == GmailService.ConnectionState.CONNECTED;
        String email = connected ? gmailService.getConnectedEmail() : null;
        return new GmailStatusResponse(connected, email != null ? email : "", state.name(),
                scheduler.isScanning(), scheduler.getLastReport());
    }
}
