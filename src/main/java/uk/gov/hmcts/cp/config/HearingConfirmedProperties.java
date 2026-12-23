package uk.gov.hmcts.cp.config;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * {@code cp.hearing-confirmed.*} retries and stale sweep of the confirmation to Libra (feature 008, research R8, Q5). The
 * subscription settings under the same prefix (feature 007's {@code client-id}, {@code subscription-name},
 * {@code selector}, {@code http-client}) are read where they are used.
 */
@Getter
@Setter
@Validated
@ConfigurationProperties("cp.hearing-confirmed")
public class HearingConfirmedProperties {

    /** Back-offs of a confirmation that was not delivered or whose lookup failed; then it is parked. */
    @NotEmpty
    private List<Duration> retryDurations = new ArrayList<>(List.of(Duration.ofSeconds(5), Duration.ofSeconds(10),
            Duration.ofSeconds(20)));

    /** A row SENDING longer than this was interrupted (the pod stopped mid-call): parked as outcome unknown (R5). */
    @NotNull
    private Duration staleSendingThreshold = Duration.ofMinutes(5);

    @NotNull
    private Duration staleSendingSweepInterval = Duration.ofMinutes(1);

    @AssertTrue(message = "cp.hearing-confirmed retry durations, stale threshold and sweep interval must be positive")
    public boolean isDurationsPositive() {
        return retryDurations != null && !retryDurations.isEmpty()
                && Stream.concat(retryDurations.stream(), Stream.of(staleSendingThreshold, staleSendingSweepInterval))
                        .allMatch(d -> d != null && d.isPositive());
    }
}
