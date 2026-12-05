package com.jobtracker.backend.gmail;

import com.google.api.client.http.javanet.NetHttpTransport;

/** Lets tests in other packages reach GmailService's package-private HTTP transport. */
public final class GmailServiceAccess {

    private GmailServiceAccess() {
    }

    public static NetHttpTransport transport(GmailService gmailService) throws Exception {
        return gmailService.getHttpTransport();
    }
}
