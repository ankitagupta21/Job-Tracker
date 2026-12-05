package com.jobtracker.backend.gmail;

import com.google.api.client.auth.oauth2.Credential;
import com.google.api.client.auth.oauth2.TokenResponse;
import com.google.api.client.googleapis.auth.oauth2.GoogleAuthorizationCodeFlow;
import com.google.api.client.googleapis.auth.oauth2.GoogleClientSecrets;
import com.google.api.client.http.GenericUrl;
import com.google.api.client.http.HttpRequest;
import com.google.api.client.http.HttpResponse;
import com.google.api.client.http.UrlEncodedContent;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.client.util.store.FileDataStoreFactory;
import com.google.api.services.gmail.Gmail;
import com.google.api.services.gmail.GmailScopes;
import com.google.api.services.gmail.model.ListMessagesResponse;
import com.google.api.services.gmail.model.Message;
import com.google.api.services.gmail.model.MessagePart;
import com.google.api.services.gmail.model.MessagePartHeader;
import com.jobtracker.backend.privacy.EgressCheckedHttp;
import com.jobtracker.backend.privacy.EgressPolicy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Service
@Slf4j
@RequiredArgsConstructor
public class GmailService {

    private final EgressPolicy egressPolicy;

    private static final GsonFactory JSON_FACTORY = GsonFactory.getDefaultInstance();
    private static final List<String> SCOPES = List.of(GmailScopes.GMAIL_READONLY);
    private static final String USER = "me";
    private static final String REVOKE_URL = "https://oauth2.googleapis.com/revoke";

    @Value("${gmail.credentials.path}")
    private String credentialsPath;

    @Value("${gmail.tokens.path}")
    private String tokensPath;

    private NetHttpTransport httpTransport;

    private GoogleAuthorizationCodeFlow buildFlow() throws IOException, GeneralSecurityException {
        NetHttpTransport transport = getHttpTransport();

        InputStream in = new FileInputStream(credentialsPath);
        GoogleClientSecrets clientSecrets = GoogleClientSecrets.load(JSON_FACTORY,
                new InputStreamReader(in));

        return new GoogleAuthorizationCodeFlow.Builder(
                transport, JSON_FACTORY, clientSecrets, SCOPES)
                .setDataStoreFactory(new FileDataStoreFactory(new File(tokensPath)))
                .setAccessType("offline")
                .build();
    }

    /** Every Gmail and OAuth request goes through this transport, which enforces the privacy allowlist. */
    NetHttpTransport getHttpTransport() throws GeneralSecurityException, IOException {
        if (httpTransport == null) {
            httpTransport = EgressCheckedHttp.googleTransport(egressPolicy);
        }
        return httpTransport;
    }

    public String getAuthorizationUrl(String redirectUri) throws IOException, GeneralSecurityException {
        return buildFlow().newAuthorizationUrl()
                .setRedirectUri(redirectUri)
                .build();
    }

    public void exchangeCodeForToken(String code, String redirectUri)
            throws IOException, GeneralSecurityException {
        GoogleAuthorizationCodeFlow flow = buildFlow();
        TokenResponse tokenResponse = flow.newTokenRequest(code)
                .setRedirectUri(redirectUri)
                .execute();
        flow.createAndStoreCredential(tokenResponse, USER);
        log.info("Gmail token stored successfully");
    }

    public Gmail getGmailClient() throws IOException, GeneralSecurityException {
        GoogleAuthorizationCodeFlow flow = buildFlow();
        Credential credential = flow.loadCredential(USER);
        if (credential == null) {
            throw new IllegalStateException("Gmail not connected");
        }
        return new Gmail.Builder(getHttpTransport(), JSON_FACTORY, credential)
                .setApplicationName("Job Tracker")
                .build();
    }

    public boolean isConnected() {
        try {
            return buildFlow().loadCredential(USER) != null;
        } catch (Exception e) {
            return false;
        }
    }

    /** True when a Google OAuth client file (credentials.json) is present. */
    public boolean isConfigured() {
        return new File(credentialsPath).isFile();
    }

    public enum ConnectionState {
        /** credentials.json is missing, so Gmail can't be connected at all. */
        NOT_CONFIGURED,
        /** credentials.json exists but the user hasn't authorised yet. */
        NOT_CONNECTED,
        /** A token is stored and Gmail accepts it. */
        CONNECTED,
        /** A token is stored but Gmail rejects it (revoked or expired). */
        TOKEN_INVALID
    }

    /**
     * Verifies the stored token against Gmail instead of just checking that one exists,
     * so an expired or revoked token isn't reported as "connected".
     */
    public ConnectionState getConnectionState() {
        if (!isConfigured()) {
            return ConnectionState.NOT_CONFIGURED;
        }
        if (!isConnected()) {
            return ConnectionState.NOT_CONNECTED;
        }
        return getConnectedEmail() != null ? ConnectionState.CONNECTED : ConnectionState.TOKEN_INVALID;
    }

    public String getConnectedEmail() {
        try {
            return getGmailClient().users().getProfile(USER).execute().getEmailAddress();
        } catch (Exception e) {
            return null;
        }
    }

    public void disconnect() {
        revokeToken();

        try {
            File tokenDir = new File(tokensPath);
            if (tokenDir.exists()) {
                for (File file : Objects.requireNonNull(tokenDir.listFiles())) {
                    file.delete();
                }
            }
            log.info("Gmail disconnected successfully");
        } catch (Exception e) {
            log.error("Error deleting local Gmail tokens", e);
        }
    }

    private void revokeToken() {
        try {
            GoogleAuthorizationCodeFlow flow = buildFlow();
            Credential credential = flow.loadCredential(USER);
            if (credential == null) {
                return;
            }

            String token = credential.getRefreshToken() != null
                    ? credential.getRefreshToken()
                    : credential.getAccessToken();
            if (token == null) {
                return;
            }

            // Same checked transport as every other Google call. The token goes in the form
            // body, not the URL, so it can't end up in proxy or server URL logs.
            HttpRequest request = getHttpTransport().createRequestFactory().buildPostRequest(
                    new GenericUrl(REVOKE_URL), new UrlEncodedContent(Map.of("token", token)));
            request.setConnectTimeout(5000);
            request.setReadTimeout(5000);
            request.setThrowExceptionOnExecuteError(false);
            HttpResponse response = request.execute();
            try {
                log.info("Gmail token revocation response: {}", response.getStatusCode());
            } finally {
                response.disconnect();
            }
        } catch (Exception e) {
            log.warn("Could not revoke Gmail token with Google (continuing to delete local token): {}",
                    e.getMessage());
        }
    }

    static final String JOB_QUERY = "(application OR interview OR offer OR rejected OR assessment OR "
            + "candidacy OR \"next steps\" OR position OR recruiter) "
            + "-category:promotions -category:social";

    /**
     * Lists the ids of all matching messages received after {@code after}, following every
     * result page (Gmail returns at most 500 per page), up to {@code maxIds} ids.
     *
     * @return ids, newest first (Gmail's order); empty means Gmail answered and nothing matched.
     * @throws GmailFetchException if Gmail couldn't be read. Callers must not treat this as
     *         "no emails", or the scan marker would skip messages that were never read.
     */
    public List<String> listMessageIdsSince(LocalDateTime after, int maxIds) {
        try {
            Gmail gmail = getGmailClient();
            long epochSeconds = after.atZone(ZoneId.systemDefault()).toEpochSecond();
            String query = JOB_QUERY + " after:" + epochSeconds;

            List<String> ids = new ArrayList<>();
            String pageToken = null;
            do {
                ListMessagesResponse response = gmail.users().messages()
                        .list(USER)
                        .setQ(query)
                        .setMaxResults(500L)
                        .setPageToken(pageToken)
                        .execute();
                if (response.getMessages() != null) {
                    response.getMessages().forEach(m -> ids.add(m.getId()));
                }
                pageToken = response.getNextPageToken();
            } while (pageToken != null && ids.size() < maxIds);

            log.info("Gmail search after {} matched {} messages", after, ids.size());
            return ids.size() > maxIds ? ids.subList(0, maxIds) : ids;
        } catch (Exception e) {
            throw new GmailFetchException("Failed to list Gmail messages", e);
        }
    }

    /**
     * Downloads the full messages for the given ids (in parallel).
     *
     * @throws GmailFetchException if any message can't be downloaded. One missing message
     *         fails the whole call so the caller never moves its marker past it.
     */
    public List<Message> getMessages(List<String> ids) {
        if (ids.isEmpty())
            return List.of();
        try {
            Gmail gmail = getGmailClient();
            ExecutorService executor = Executors.newFixedThreadPool(10);
            try {
                List<CompletableFuture<Message>> futures = ids.stream()
                        .map(id -> CompletableFuture.supplyAsync(() -> {
                            try {
                                return gmail.users().messages().get(USER, id).setFormat("full").execute();
                            } catch (IOException e) {
                                throw new GmailFetchException("Failed to fetch message " + id, e);
                            }
                        }, executor))
                        .toList();
                try {
                    return futures.stream().map(CompletableFuture::join).toList();
                } catch (CompletionException e) {
                    throw e.getCause() instanceof GmailFetchException gfe ? gfe
                            : new GmailFetchException("Failed to fetch Gmail messages", e.getCause());
                }
            } finally {
                executor.shutdown();
            }
        } catch (GmailFetchException e) {
            throw e;
        } catch (Exception e) {
            throw new GmailFetchException("Failed to fetch Gmail messages", e);
        }
    }

    public String getSubject(Message message) {
        return getHeader(message, "Subject");
    }

    public String getFrom(Message message) {
        return getHeader(message, "From");
    }

    public String getBody(Message message) {
        try {
            MessagePart payload = message.getPayload();
            if (payload == null)
                return "";

            // Single part
            if (payload.getBody() != null && payload.getBody().getData() != null) {
                return decodeBase64(payload.getBody().getData());
            }

            // Multipart
            if (payload.getParts() != null) {
                for (MessagePart part : payload.getParts()) {
                    if ("text/plain".equals(part.getMimeType()) && part.getBody() != null) {
                        return decodeBase64(part.getBody().getData());
                    }
                }
            }
        } catch (Exception e) {
            log.error("Error getting email body", e);
        }
        return "";
    }

    private String getHeader(Message message, String name) {
        if (message.getPayload() == null || message.getPayload().getHeaders() == null)
            return "";
        return message.getPayload().getHeaders().stream()
                .filter(h -> name.equalsIgnoreCase(h.getName()))
                .map(MessagePartHeader::getValue)
                .findFirst()
                .orElse("");
    }

    private String decodeBase64(String data) {
        byte[] decoded = Base64.getUrlDecoder().decode(data);
        return new String(decoded, StandardCharsets.UTF_8);
    }
}
