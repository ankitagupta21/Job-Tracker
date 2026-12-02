package com.jobtracker.backend.scheduler;

import com.jobtracker.backend.entity.ScanState;
import com.jobtracker.backend.gmail.GmailFetchException;
import com.jobtracker.backend.gmail.GmailService;
import com.jobtracker.backend.gmail.GmailService.ConnectionState;
import com.jobtracker.backend.repository.ScanStateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

/**
 * The scan marker (ScanState.lastScannedAt) decides which emails the next scan looks at.
 * It must only move after Gmail was actually read, otherwise emails are skipped forever.
 */
@ExtendWith(MockitoExtension.class)
class GmailSchedulerTest {

    @Mock GmailService gmailService;
    @Mock ScanStateRepository scanStateRepository;
    @Mock com.jobtracker.backend.utils.EmailParser emailParser;
    @Mock com.jobtracker.backend.repository.ApplicationRepository applicationRepository;
    @Mock com.jobtracker.backend.repository.StatusHistoryRepository statusHistoryRepository;
    @Mock com.jobtracker.backend.repository.GmailThreadRepository gmailThreadRepository;

    @InjectMocks GmailScheduler scheduler;

    @BeforeEach
    void enableScanning() {
        ReflectionTestUtils.setField(scheduler, "scanEnabled", true);
    }

    @ParameterizedTest
    @EnumSource(value = ConnectionState.class, names = {"NOT_CONFIGURED", "NOT_CONNECTED", "TOKEN_INVALID"})
    void skipsScanWithoutTouchingMarkerWhenNotUsable(ConnectionState state) {
        when(gmailService.getConnectionState()).thenReturn(state);

        scheduler.scanGmail();

        verify(gmailService, never()).fetchRecentMessages(anyInt(), any());
        verify(scanStateRepository, never()).save(any());
    }

    @Test
    void failedFetchLeavesMarkerUnchanged() {
        when(gmailService.getConnectionState()).thenReturn(ConnectionState.CONNECTED);
        when(scanStateRepository.findAll()).thenReturn(List.of(stateAt(LocalDateTime.of(2026, 9, 1, 0, 0))));
        when(gmailService.fetchRecentMessages(anyInt(), any()))
                .thenThrow(new GmailFetchException("invalid_grant", null));

        scheduler.scanGmail();

        verify(scanStateRepository, never()).save(any());
    }

    @Test
    void successfulFetchWithNoEmailsStillAdvancesMarker() {
        LocalDateTime previous = LocalDateTime.of(2026, 9, 1, 0, 0);
        when(gmailService.getConnectionState()).thenReturn(ConnectionState.CONNECTED);
        when(scanStateRepository.findAll()).thenReturn(List.of(stateAt(previous)));
        when(gmailService.fetchRecentMessages(anyInt(), any())).thenReturn(List.of());

        scheduler.scanGmail();

        ArgumentCaptor<ScanState> saved = ArgumentCaptor.forClass(ScanState.class);
        verify(scanStateRepository).save(saved.capture());
        assertThat(saved.getValue().getLastScannedAt()).isAfter(previous);
    }

    @Test
    void disabledScanningDoesNothing() {
        ReflectionTestUtils.setField(scheduler, "scanEnabled", false);

        scheduler.scanGmail();

        verifyNoInteractions(gmailService, scanStateRepository);
    }

    private static ScanState stateAt(LocalDateTime time) {
        ScanState state = new ScanState();
        state.setLastScannedAt(time);
        return state;
    }
}
