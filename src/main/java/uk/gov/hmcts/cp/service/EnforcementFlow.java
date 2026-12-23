package uk.gov.hmcts.cp.service;

import java.util.Arrays;
import java.util.Optional;
import java.util.Set;

/**
 * The enforcement flows a job belongs to, by its cp-task-manager task name (feature 008, contracts/parked-job.md). Used
 * in the {@code PARKED} line and as the {@code flow} tag of the parked-job metrics.
 */
public enum EnforcementFlow {
    /** Task 1: process a share and send it to Libra. */
    HEARING_RESULTED(NotificationTasks.PROCESS_ENFORCEMENT_NOTIFICATION),
    /** Task 2: publish the share's GOB data event. */
    GOB_DATA(NotificationTasks.PUBLISH_GOB_DATA, NowsDataFailedOutbox.PUBLISH_NOWS_DATA_FAILED),
    /** The team email (feature 005). */
    RESULT_NOTIFICATION(ResultNotificationTasks.RESOLVE_RESULT_NOTIFICATION, ResultNotificationTasks.MATCH_RESULT_NOTIFICATION,
            ResultNotificationTasks.DISPATCH_RESULT_NOTIFICATION_EMAIL, ResultNotificationTasks.UPLOAD_CASE_MATERIAL),
    /** Confirming a hearing to Libra (user story 3). */
    HEARING_CONFIRMED(HearingConfirmationTasks.CONFIRM_HEARING);

    private final Set<String> taskNames;

    EnforcementFlow(final String... taskNames) {
        this.taskNames = Set.of(taskNames);
    }

    /** The flow a task belongs to, or empty for a task name no flow claims. */
    public static Optional<EnforcementFlow> ofTask(final String taskName) {
        return Arrays.stream(values()).filter(flow -> flow.taskNames.contains(taskName)).findFirst();
    }
}
