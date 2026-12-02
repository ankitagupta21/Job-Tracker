package com.jobtracker.backend.scheduler;

import com.google.api.services.gmail.model.Message;
import com.jobtracker.backend.ai.OllamaUnavailableException;
import com.jobtracker.backend.entity.ScanState;
import com.jobtracker.backend.gmail.GmailFetchException;
import com.jobtracker.backend.gmail.GmailService;
import com.jobtracker.backend.gmail.GmailService.ConnectionState;
import com.jobtracker.backend.repository.ApplicationRepository;
import com.jobtracker.backend.repository.GmailThreadRepository;
import com.jobtracker.backend.repository.ScanStateRepository;
import com.jobtracker.backend.repository.StatusHistoryRepository;
import com.jobtracker.backend.scheduler.GmailScheduler.ScanOutcome;
import com.jobtracker.backend.utils.EmailParser;
import com.jobtracker.backend.utils.EmailParser.ParsedEmail;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * The scan marker (ScanState.lastScannedAt) decides which emails the next scan looks at.
 * It must only move past an email once that email has really been handled, otherwise the
 * email is skipped forever.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class GmailSchedulerTest {

    private static final LocalDateTime PREVIOUS_MARKER = LocalDateTime.of(2026, 9, 1, 0, 0);
    private static final long MARKER_MILLIS =
            PREVIOUS_MARKER.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();

    @Mock GmailService gmailService;
    @Mock ScanStateRepository scanStateRepository;
    @Mock EmailParser emailParser;
    @Mock ApplicationRepository applicationRepository;
    @Mock StatusHistoryRepository statusHistoryRepository;
    @Mock GmailThreadRepository gmailThreadRepository;

    @InjectMocks GmailScheduler scheduler;

    private ScanState state;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(scheduler, "scanEnabled", true);
        ReflectionTestUtils.setField(scheduler, "batchSize", 25);
        ReflectionTestUtils.setField(scheduler, "initialLookbackDays", 30);

        state = new ScanState();
        state.setLastScannedAt(PREVIOUS_MARKER);
        when(scanStateRepository.findAll()).thenReturn(List.of(state));
        when(gmailService.getConnectionState()).thenReturn(ConnectionState.CONNECTED);
        when(gmailService.getSubject(any())).thenReturn("subject");
        when(gmailService.getFrom(any())).thenReturn("from");
        when(gmailService.getBody(any())).thenReturn("body");
    }

    @ParameterizedTest
    @EnumSource(value = ConnectionState.class, names = {"NOT_CONFIGURED", "NOT_CONNECTED", "TOKEN_INVALID"})
    void skipsScanWithoutTouchingMarkerWhenNotUsable(ConnectionState connectionState) {
        when(gmailService.getConnectionState()).thenReturn(connectionState);

        scheduler.scanGmail();

        verify(gmailService, never()).listMessageIdsSince(any(), anyInt());
        verify(scanStateRepository, never()).save(any());
        assertThat(scheduler.getLastReport().outcome()).isEqualTo(ScanOutcome.SKIPPED);
    }

    @Test
    void failedListingLeavesMarkerUnchanged() {
        when(gmailService.listMessageIdsSince(any(), anyInt()))
                .thenThrow(new GmailFetchException("invalid_grant", null));

        scheduler.scanGmail();

        verify(scanStateRepository, never()).save(any());
        assertThat(state.getLastScannedAt()).isEqualTo(PREVIOUS_MARKER);
        assertThat(scheduler.getLastReport().outcome()).isEqualTo(ScanOutcome.FAILED);
    }

    @Test
    void failedDownloadLeavesMarkerUnchanged() {
        when(gmailService.listMessageIdsSince(any(), anyInt())).thenReturn(List.of("m1"));
        when(gmailService.getMessages(anyList())).thenThrow(new GmailFetchException("timeout", null));

        scheduler.scanGmail();

        verify(scanStateRepository, never()).save(any());
        assertThat(state.getLastScannedAt()).isEqualTo(PREVIOUS_MARKER);
    }

    @Test
    void noMatchingEmailsLeavesMarkerUnchanged() {
        when(gmailService.listMessageIdsSince(any(), anyInt())).thenReturn(List.of());

        scheduler.scanGmail();

        verify(scanStateRepository, never()).save(any());
        assertThat(scheduler.getLastReport().outcome()).isEqualTo(ScanOutcome.SUCCESS);
    }

    @Test
    void processesOldestFirstAndMovesMarkerToLastEmail() {
        Message older = message("old", 1_000);
        Message newer = message("new", 2_000);
        // Gmail lists newest first
        when(gmailService.listMessageIdsSince(any(), anyInt())).thenReturn(List.of("new", "old"));
        when(gmailService.getMessages(List.of("old", "new"))).thenReturn(List.of(newer, older));
        when(emailParser.parse(any(), any(), any())).thenReturn(notAJobEmail());

        scheduler.scanGmail();

        InOrder order = inOrder(gmailService);
        order.verify(gmailService).getSubject(older);
        order.verify(gmailService).getSubject(newer);
        assertThat(state.getLastScannedAt()).isEqualTo(time(2_000));
        verify(scanStateRepository, times(2)).save(state);
    }

    @Test
    void ollamaOutagePausesScanAndKeepsMarkerBeforeUnclassifiedEmail() {
        Message first = message("a", 1_000);
        Message second = message("b", 2_000);
        when(gmailService.listMessageIdsSince(any(), anyInt())).thenReturn(List.of("b", "a"));
        when(gmailService.getMessages(anyList())).thenReturn(List.of(first, second));
        when(emailParser.parse(any(), any(), any()))
                .thenReturn(notAJobEmail())
                .thenThrow(new OllamaUnavailableException("Read timed out", null));

        scheduler.scanGmail();

        // Marker stops at the first email, so the second is retried on the next scan.
        assertThat(state.getLastScannedAt()).isEqualTo(time(1_000));
        verify(scanStateRepository, times(1)).save(state);
        assertThat(scheduler.getLastReport().outcome()).isEqualTo(ScanOutcome.PAUSED);
    }

    @Test
    void emailsAtOrBeforeMarkerAreNotProcessedAgain() {
        Message alreadySeen = message("seen", 0); // received exactly at the marker
        when(gmailService.listMessageIdsSince(any(), anyInt())).thenReturn(List.of("seen"));
        when(gmailService.getMessages(anyList())).thenReturn(List.of(alreadySeen));

        scheduler.scanGmail();

        verifyNoInteractions(emailParser);
    }

    @Test
    void disabledScanningDoesNothing() {
        ReflectionTestUtils.setField(scheduler, "scanEnabled", false);

        scheduler.scanGmail();

        verify(gmailService, never()).getConnectionState();
        verify(scanStateRepository, never()).save(any());
    }

    /** A message received {@code millisAfterMarker} ms after the previous scan marker. */
    private static Message message(String id, long millisAfterMarker) {
        return new Message().setId(id).setThreadId("thread-" + id)
                .setInternalDate(MARKER_MILLIS + millisAfterMarker);
    }

    private static LocalDateTime time(long millisAfterMarker) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(MARKER_MILLIS + millisAfterMarker),
                ZoneId.systemDefault());
    }

    private static ParsedEmail notAJobEmail() {
        return new ParsedEmail("Acme", "Unknown", null, 0.9, "", true);
    }
}
