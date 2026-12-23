package uk.gov.hmcts.cp.messaging;

import jakarta.jms.JMSException;
import jakarta.jms.Message;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.jms.annotation.JmsListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import uk.gov.hmcts.cp.event.ConfirmedHearingEvent;
import uk.gov.hmcts.cp.service.JobLogContext;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.Optional;

/**
 * Consumes {@code public.listing.hearing-confirmed}/{@code hearing-updated} (durable, selector-filtered
 * subscription) and triggers the Libra confirmedHearing callback for any Enforcement-typed case on the
 * event. {@code public.listing.hearing-listed} is deliberately not subscribed to here - not related to
 * this flow. Active only under the {@code docker} profile, so it never tries to reach a real broker
 * outside a deployed environment (including in {@code @SpringBootTest}s).
 * <p>
 * Feature 007: copied from the enforcement gateway's {@code HearingAllocationEventListener} (renamed for the workflow's
 * "hearing confirmed" naming; its log line says "Hearing confirmed event received"). The subscription settings come
 * from {@code cp.hearing-confirmed.*} (the intake's own subscription, research R2) and the topic from
 * {@code cp.messaging.public-event-topic}. It starts with the workflow's JMS listeners ({@code ARTEMIS_LISTENER_ENABLED},
 * {@link HearingConfirmedJmsConfig}).
 * <p>
 * Feature 008: the event is saved by {@link HearingConfirmedIntake} before the message is acknowledged; a failed save is
 * redelivered (FR-019). The confirmation itself is sent by the {@code CONFIRM_HEARING} job.
 */
@Slf4j
@Component
@Profile("docker")
public class HearingConfirmedEventListener {

    /** hearing-confirmed wraps the payload under this key. */
    private static final String CONFIRMED_HEARING_KEY = "confirmedHearing";
    /** hearing-updated wraps the (identically-shaped) payload under this different key. */
    private static final String UPDATED_HEARING_KEY = "updatedHearing";
    /**
     * hearing-updated fires for ANY update to an already-allocated hearing (judiciary,
     * public-list-note, video link, etc.), not just allocation changes - this flag is the only
     * signal distinguishing a genuine date/time/location change from an unrelated one. Must gate
     * on it, otherwise every unrelated hearing edit would send a spurious duplicate Libra
     * callback. Not present on hearing-confirmed (always a genuine first allocation).
     */
    private static final String ALLOCATION_FIELD_UPDATED_KEY = "isNotificationAllocationFieldUpdated";

    private final ObjectMapper objectMapper;
    private final HearingConfirmedIntake intake;

    public HearingConfirmedEventListener(final ObjectMapper objectMapper, final HearingConfirmedIntake intake) {
        this.objectMapper = objectMapper;
        this.intake = intake;
    }

    /**
     * Feature 008 (FR-019, research R8, R16): a readable event is saved before the message is acknowledged; if the save
     * fails the exception is thrown, the transacted session rolls the message back and Artemis redelivers it (up to its
     * limit, then its dead-letter address). An event that cannot be read is acknowledged with a warning, as in feature
     * 007, so a malformed message cannot loop.
     */
    @JmsListener(
            destination = "${cp.messaging.public-event-topic}",
            subscription = "${cp.hearing-confirmed.subscription-name}",
            selector = "${cp.hearing-confirmed.selector}",
            containerFactory = HearingConfirmedJmsConfig.CONTAINER_FACTORY)
    public void onHearingConfirmedEvent(final Message message) throws JMSException {
        final String eventName = message.getStringProperty("CPPNAME");
        final String jmsMessageId = message.getJMSMessageID();
        final Optional<Received> received = read(message, eventName, jmsMessageId);
        if (received.isPresent()) {
            final ConfirmedHearingEvent event = received.get().event();
            try (JobLogContext _ = JobLogContext.forMessage(String.valueOf(event.id()), jmsMessageId)) {
                // name and ids only: the body carries case and hearing data
                log.info("Hearing confirmed event received: name={}, hearing={}, jmsMessageId={}", eventName, event.id(), jmsMessageId);
                intake.receive(eventName, event, received.get().createdAt());
            }
        }
    }

    /** The event to save, or empty when there is nothing to save (unreadable, or allocation fields unchanged). */
    private Optional<Received> read(final Message message, final String eventName, final String jmsMessageId) {
        Optional<Received> received = Optional.empty();
        try {
            final JsonNode root = objectMapper.readTree(message.getBody(String.class));
            final Optional<JsonNode> hearingNode = hearingNode(root, eventName, jmsMessageId);
            if (hearingNode.isPresent()) {
                final ConfirmedHearingEvent event = objectMapper.treeToValue(hearingNode.get(), ConfirmedHearingEvent.class);
                if (event.id() == null) {
                    log.warn("{} event without a hearing id ignored (jmsMessageId={})", eventName, jmsMessageId);
                } else {
                    received = Optional.of(new Received(event, createdAt(root, message)));
                }
            }
            // deliberately broad: an event that cannot be read is acknowledged, never redelivered in a loop (R16).
            // JMSException included: a non-text message would otherwise roll back and be redelivered.
        } catch (@SuppressWarnings("PMD.AvoidCatchingGenericException") final RuntimeException | JMSException e) {
            // class name only: a parse error message can quote the event body (constitution IV)
            log.warn("Unreadable {} event acknowledged (jmsMessageId={}): {}", eventName, jmsMessageId, e.getClass().getSimpleName());
        }
        return received;
    }

    private Optional<JsonNode> hearingNode(final JsonNode root, final String eventName, final String jmsMessageId) {
        Optional<JsonNode> node = Optional.empty();
        if (root.has(CONFIRMED_HEARING_KEY)) {
            node = Optional.of(root.get(CONFIRMED_HEARING_KEY));
        } else if (root.has(UPDATED_HEARING_KEY)) {
            if (root.path(ALLOCATION_FIELD_UPDATED_KEY).asBoolean(true)) {
                node = Optional.of(root.get(UPDATED_HEARING_KEY));
            } else {
                log.info("Skipping {} event - allocation fields unchanged (jmsMessageId={})", eventName, jmsMessageId);
            }
        } else {
            log.warn("{} event had neither '{}' nor '{}' key (jmsMessageId={})", eventName, CONFIRMED_HEARING_KEY, UPDATED_HEARING_KEY, jmsMessageId);
        }
        return node;
    }

    /**
     * When the event was created, to order events (newer wins, FR-021): the envelope's {@code _metadata.createdAt}, else
     * (it is optional on CPP public events) the time the broker received the message.
     */
    private static Instant createdAt(final JsonNode root, final Message message) throws JMSException {
        final Optional<Instant> fromMetadata = metadataCreatedAt(root);
        final Instant instant;
        if (fromMetadata.isPresent()) {
            instant = fromMetadata.get();
        } else if (message.getJMSTimestamp() > 0) {
            instant = Instant.ofEpochMilli(message.getJMSTimestamp());
        } else {
            instant = Instant.now();
        }
        return instant;
    }

    /** Empty when absent or not a date-time with an offset (found in the feature 008 review: never drop the event for it). */
    private static Optional<Instant> metadataCreatedAt(final JsonNode root) {
        final JsonNode createdAt = root.path("_metadata").path("createdAt");
        Optional<Instant> instant = Optional.empty();
        if (createdAt.isString() && !createdAt.asString().isBlank()) {
            try {
                instant = Optional.of(ZonedDateTime.parse(createdAt.asString()).toInstant());
            } catch (java.time.format.DateTimeParseException e) {
                log.warn("Unreadable _metadata.createdAt ({}): the message's own time orders it", e.getClass().getSimpleName());
            }
        }
        return instant;
    }

    private record Received(ConfirmedHearingEvent event, Instant createdAt) {
    }
}
