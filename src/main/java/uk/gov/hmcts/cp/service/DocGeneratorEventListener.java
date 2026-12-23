package uk.gov.hmcts.cp.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import uk.gov.hmcts.cp.entity.FailureKind;

import java.util.Optional;
import java.util.UUID;

/**
 * Handles {@code public.systemdocgenerator.events.document-available}/{@code generation-failed} (feature 005,
 * research.md R2, plan.md D8), delegated here by {@link uk.gov.hmcts.cp.messaging.PublicEventLoggingListener}'s
 * single, broadened-selector subscription on the CP {@code public.event} topic (not a second durable subscription
 * of its own - two containers each needing the service-wide {@code spring.jms.client-id} fails with
 * {@code InvalidClientIDException}). Matches {@code sourceCorrelationId} against this feature's own row id and
 * {@code originatingSource} against this service's own identifier; anything else is ignored (another service's
 * correlation id could coincidentally share the topic). On {@code document-available}, queues both
 * {@code DISPATCH_RESULT_NOTIFICATION_EMAIL} and (FR-020) {@code UPLOAD_CASE_MATERIAL} - two fully independent
 * branches off the same {@code DOC_READY} state (FR-010 extended to FR-020).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DocGeneratorEventListener {

    /* default */ static final String ORIGINATING_SOURCE = "service-cp-crime-results-enforcementworkflow";
    private static final String CPPNAME_DOCUMENT_AVAILABLE = "public.systemdocgenerator.events.document-available";
    private static final String CPPNAME_GENERATION_FAILED = "public.systemdocgenerator.events.generation-failed";

    private final ResultNotificationStore store;
    private final ResultNotificationTasks tasks;
    private final ResultNotificationParker parker;
    private final ObjectMapper objectMapper;

    public void handle(final String cppname, final String body) {
        final DocGeneratorEvent event = objectMapper.readValue(body, DocGeneratorEvent.class);
        if (!ORIGINATING_SOURCE.equals(event.originatingSource()) || event.sourceCorrelationId() == null) {
            return;
        }
        final Optional<UUID> id = Optional.of(UUID.fromString(event.sourceCorrelationId()))
                .filter(rowId -> store.find(rowId).isPresent());
        id.ifPresent(rowId -> {
            if (CPPNAME_DOCUMENT_AVAILABLE.equals(cppname)) {
                // feature 008 (FR-011): only for a row waiting for its document; a second document never starts a second email.
                // The row and both jobs are saved together: a failure leaves the row waiting, so the redelivery queues them
                if (!store.markDocReady(rowId, () -> {
                    tasks.queueDispatchEmail(rowId);
                    // FR-020: independent of the email path (FR-010) - queued alongside, not nested inside, dispatch
                    tasks.queueUploadCaseMaterial(rowId);
                })) {
                    log.info("Enforcement result notification {}: document-available ignored, the row no longer waits", rowId);
                }
            } else if (CPPNAME_GENERATION_FAILED.equals(cppname)) {
                // feature 008 (FR-023): parked for a restart; the reason text is neither saved nor logged (FR-025)
                if (!parker.failDocument(rowId, FailureKind.NOT_DELIVERED, ResultNotificationParker.DOC_GENERATION_FAILED)) {
                    log.info("Enforcement result notification {}: generation-failed ignored, the row no longer waits", rowId);
                }
            } else {
                log.warn("Unrecognised systemdocgenerator event {} for {}", cppname, rowId);
            }
        });
    }

    /* default */ record DocGeneratorEvent(String sourceCorrelationId, String originatingSource, String destinationFileUri,
                                           String reason) {
    }
}
