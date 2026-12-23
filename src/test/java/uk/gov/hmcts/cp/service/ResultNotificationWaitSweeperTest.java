package uk.gov.hmcts.cp.service;

import org.junit.jupiter.api.Test;
import uk.gov.hmcts.cp.config.ResultNotificationProperties;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.entity.ResultNotificationStatus;
import uk.gov.hmcts.cp.repository.EnforcementResultNotificationRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Feature 008 (FR-023, research R9; tasks T050): a row waiting for the document service or GOV.UK Notify past its limit
 * is parked with its step's job; a younger row is not found, so it is left alone.
 */
class ResultNotificationWaitSweeperTest {

    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    private static final UUID DOC = UUID.randomUUID();
    private static final UUID EMAIL = UUID.randomUUID();

    private final EnforcementResultNotificationRepository repository = mock(EnforcementResultNotificationRepository.class);
    private final ResultNotificationParker parker = mock(ResultNotificationParker.class);
    private final ResultNotificationProperties properties = new ResultNotificationProperties();
    private final ResultNotificationWaitSweeper sweeper =
            new ResultNotificationWaitSweeper(repository, parker, properties, Clock.fixed(NOW, ZoneOffset.UTC),
                    new uk.gov.hmcts.cp.config.EnforcementFlag(true));

    @Test
    void a_document_waited_for_too_long_should_be_parked_as_a_timeout() {
        when(repository.findWaitingSince(ResultNotificationStatus.DOC_REQUESTED, NOW.minus(Duration.ofMinutes(30)))).thenReturn(List.of(DOC));
        when(repository.findWaitingSince(ResultNotificationStatus.EMAIL_REQUESTED, NOW.minus(Duration.ofMinutes(30)))).thenReturn(List.of());
        when(parker.failDocument(DOC, FailureKind.NOT_DELIVERED, ResultNotificationParker.DOC_TIMEOUT)).thenReturn(true);

        sweeper.sweep();

        verify(parker).failDocument(DOC, FailureKind.NOT_DELIVERED, ResultNotificationParker.DOC_TIMEOUT);
        verify(parker, never()).failEmail(any(), any(), any());
    }

    @Test
    void an_email_waited_for_too_long_should_be_parked_as_outcome_unknown() {
        properties.setEmailWaitLimit(Duration.ofMinutes(45));
        when(repository.findWaitingSince(ResultNotificationStatus.DOC_REQUESTED, NOW.minus(Duration.ofMinutes(30)))).thenReturn(List.of());
        when(repository.findWaitingSince(ResultNotificationStatus.EMAIL_REQUESTED, NOW.minus(Duration.ofMinutes(45)))).thenReturn(List.of(EMAIL));

        sweeper.sweep();

        verify(parker).failEmail(EMAIL, FailureKind.OUTCOME_UNKNOWN, ResultNotificationParker.EMAIL_OUTCOME_UNKNOWN);
        verify(parker, never()).failDocument(any(), any(), any());
    }

    @Test
    void nothing_waiting_too_long_should_park_nothing() {
        when(repository.findWaitingSince(any(), any())).thenReturn(List.of());

        sweeper.sweep();

        verify(parker, never()).failDocument(any(), any(), any());
        verify(parker, never()).failEmail(any(), any(), any());
    }

    // feature 008 review: with enforcement off the replies are not consumed, so a wait is never parked
    @Test
    void with_enforcement_off_nothing_should_be_swept() {
        new ResultNotificationWaitSweeper(repository, parker, properties, Clock.fixed(NOW, ZoneOffset.UTC),
                new uk.gov.hmcts.cp.config.EnforcementFlag(false)).sweep();

        org.mockito.Mockito.verifyNoInteractions(repository, parker);
    }
}
