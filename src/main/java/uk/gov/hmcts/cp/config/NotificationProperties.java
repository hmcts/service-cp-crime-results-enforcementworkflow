package uk.gov.hmcts.cp.config;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotEmpty;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** {@code cp.notification.*}: enforcement notifications from the results-processing Function App (feature 003). */
@Getter
@Setter
@Validated
@ConfigurationProperties("cp.notification")
public class NotificationProperties {

    /**
     * System users (CJSCPPUID) allowed to notify (spec FR-003, research R2). Empty means nobody can: the endpoint is
     * closed until the environment configures its Function App's system user.
     */
    private List<String> allowedSystemUsers = new ArrayList<>();

    /** Back-off between the attempts of a stage (research R10): 3 retries after the first attempt. */
    @NotEmpty
    private List<Duration> retryDurations = new ArrayList<>(List.of(Duration.ofSeconds(10), Duration.ofSeconds(60),
            Duration.ofSeconds(300)));

    /** Back-off between the attempts of Task 2, publishing the GOB data event (feature 008, Q5): 5, 10 and 20 s. */
    @NotEmpty
    private List<Duration> publishRetryDurations = new ArrayList<>(List.of(Duration.ofSeconds(5), Duration.ofSeconds(10),
            Duration.ofSeconds(20)));

    /**
     * Feature 008 (US5, FR-017, research R11): when a share's Task 1 or Task 2 is parked, tell hearing-nows that its held
     * NOWs will get no GOB data ({@code public.enforcementworkflow.enforcement-nows-data-failed}). Off by default: turn it
     * on only once hearing-nows subscribes (quickstart §4 step 6).
     */
    private boolean nowsDataFailedEventEnabled;

    @AssertTrue(message = "cp.notification.retry-durations and publish-retry-durations must be positive durations")
    public boolean isDurationsPositive() {
        return retryDurations.stream().allMatch(d -> !d.isNegative() && !d.isZero())
                && publishRetryDurations.stream().allMatch(d -> !d.isNegative() && !d.isZero());
    }

    public boolean isAllowed(final String systemUser) {
        return systemUser != null && allowedSystemUsers.stream().anyMatch(systemUser::equalsIgnoreCase);
    }
}
