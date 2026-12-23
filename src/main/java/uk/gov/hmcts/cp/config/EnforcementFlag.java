package uk.gov.hmcts.cp.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The umbrella enforcement feature flag (feature 008, FR-028, research R14; ADR-007, Proposed): one switch for all
 * CCT-1222 enforcement logic in this service, {@code cp.enforcement.enabled} ({@code ENFORCEMENT_ENABLED}), off by
 * default. Read once at startup; changing it needs a restart.
 *
 * <p>While it is off:
 * <ul>
 *   <li>no enforcement JMS listener starts ({@code PublicEventJmsConfig}, {@code HearingConfirmedJmsConfig}), so no
 *       durable subscription on {@code public.event} is created or used;</li>
 *   <li>the GOV.UK Notify reply processor does not start ({@code GovUkNotifyServiceBusConfig});</li>
 *   <li>{@code POST /enforcement-notifications} accepts nothing (503 {@code ENFORCEMENT_DISABLED}, interim answer of
 *       O-5);</li>
 *   <li>cp-task-manager picks up no job ({@code TaskManagerConfig}): every job in this service is enforcement work,
 *       so no call to the gateway, no GOB data event and no team email.</li>
 * </ul>
 */
@Component
public class EnforcementFlag {

    /** The setting's name, for conditions and messages. */
    public static final String PROPERTY = "cp.enforcement.enabled";

    private final boolean enabled;

    public EnforcementFlag(@Value("${" + PROPERTY + ":false}") final boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isEnabled() {
        return enabled;
    }

    /** {@code on} or {@code off}, for the startup line. */
    public String state() {
        return enabled ? "on" : "off";
    }
}
