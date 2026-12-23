package uk.gov.hmcts.cp.service;

import uk.gov.hmcts.cp.taskmanager.domain.ExecutionInfo;
import uk.gov.hmcts.cp.taskmanager.domain.ExecutionStatus;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 008: a task's result is a parked job (start 2050-01-01, not retried, kept as INPROGRESS). */
final class ParkedAssertions {

    private ParkedAssertions() {
    }

    static void assertParked(final ExecutionInfo next) {
        assertThat(next.getExecutionStatus()).isEqualTo(ExecutionStatus.INPROGRESS);
        assertThat(next.isShouldRetry()).isFalse();
        assertThat(next.getAssignedTaskStartTime()).isEqualTo(JobParking.PARKED_UNTIL);
    }
}
