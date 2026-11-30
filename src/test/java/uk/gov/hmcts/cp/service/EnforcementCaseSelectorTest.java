package uk.gov.hmcts.cp.service;

import org.junit.jupiter.api.Test;
import uk.gov.hmcts.cp.event.HearingResultedEvent;
import uk.gov.hmcts.cp.support.Fixtures;

import java.util.UUID;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class EnforcementCaseSelectorTest {

    private final EnforcementCaseSelector selector = new EnforcementCaseSelector("GAPGD00");

    @Test
    void enforcement_case_should_be_selected_with_its_defendant() {
        final HearingResultedEvent event = Fixtures.event("hearing-resulted-enforcement.json");

        final SelectionResult result = selector.select(event);

        assertThat(result).isInstanceOfSatisfying(SelectionResult.Selected.class, selected -> {
            assertThat(selected.prosecutionCase().prosecutionCaseIdentifier().caseURN()).isEqualTo("E012345678");
            assertThat(selected.defendant().prosecutionAuthorityReference()).isEqualTo("1234567890");
        });
    }

    @Test
    void non_enforcement_case_should_be_skipped() {
        final SelectionResult result = selector.select(Fixtures.event("hearing-resulted-non-enforcement.json"));

        assertThat(result).isEqualTo(new SelectionResult.Skipped(SkipReason.NO_ENFORCEMENT_CASE));
    }

    @Test
    void authority_code_should_come_from_configuration() {
        final EnforcementCaseSelector otherAuthority = new EnforcementCaseSelector("GAFTL00");

        assertThat(otherAuthority.select(Fixtures.event("hearing-resulted-non-enforcement.json")))
                .isInstanceOf(SelectionResult.Selected.class);
        assertThat(otherAuthority.select(Fixtures.event("hearing-resulted-enforcement.json")))
                .isEqualTo(new SelectionResult.Skipped(SkipReason.NO_ENFORCEMENT_CASE));
    }

    // feature 002 FR-016: a reshare of an in-scope Enforcement case is never sent to GOB but reuses the GOB data received
    @Test
    void reshare_of_an_enforcement_case_should_be_selected_as_a_reshare() {
        assertThat(selector.select(Fixtures.event("hearing-resulted-reshare.json"))).isInstanceOfSatisfying(SelectionResult.Reshare.class,
                reshare -> assertThat(reshare.defendant().prosecutionAuthorityReference()).isEqualTo("1234567890"));
    }

    @Test
    void reshare_of_an_out_of_scope_shape_should_still_be_skipped() {
        final HearingResultedEvent twoDefendants = Fixtures.event("hearing-resulted-two-defendants.json");
        final HearingResultedEvent reshared = new HearingResultedEvent(twoDefendants.hearing(), true, twoDefendants.sharedTime(),
                twoDefendants.hearingDay());

        assertThat(selector.select(reshared)).isEqualTo(new SelectionResult.Skipped(SkipReason.MULTIPLE_DEFENDANTS));
    }

    @Test
    void more_than_one_enforcement_case_should_be_skipped() {
        assertThat(selector.select(Fixtures.event("hearing-resulted-two-enforcement-cases.json")))
                .isEqualTo(new SelectionResult.Skipped(SkipReason.MULTIPLE_ENFORCEMENT_CASES));
    }

    @Test
    void more_than_one_defendant_should_be_skipped() {
        assertThat(selector.select(Fixtures.event("hearing-resulted-two-defendants.json")))
                .isEqualTo(new SelectionResult.Skipped(SkipReason.MULTIPLE_DEFENDANTS));
    }

    @Test
    void linked_application_should_be_skipped() {
        assertThat(selector.select(Fixtures.event("hearing-resulted-linked-application.json")))
                .isEqualTo(new SelectionResult.Skipped(SkipReason.LINKED_APPLICATION));
    }

    @Test
    void enforcement_case_without_defendants_should_be_skipped_as_no_defendant() {
        final HearingResultedEvent base = Fixtures.event("hearing-resulted-enforcement.json");
        final HearingResultedEvent.ProsecutionCase pc = base.hearing().prosecutionCases().getFirst();
        final HearingResultedEvent event = new HearingResultedEvent(new HearingResultedEvent.Hearing(base.hearing().id(),
                base.hearing().courtCentre(), List.of(new HearingResultedEvent.ProsecutionCase(pc.id(),
                        pc.prosecutionCaseIdentifier(), List.of())), null, null), false, base.sharedTime(), base.hearingDay());

        assertThat(selector.select(event)).isEqualTo(new SelectionResult.Skipped(SkipReason.NO_DEFENDANT));
    }

    @Test
    void event_without_hearing_should_be_skipped() {
        assertThat(selector.select(new HearingResultedEvent(null, false, null, null)))
                .isEqualTo(new SelectionResult.Skipped(SkipReason.NO_ENFORCEMENT_CASE));
    }

    // Principle IX: a missing isReshare (required on the event) is not assumed to be a first share
    @Test
    void missing_reshare_flag_should_be_skipped() {
        final HearingResultedEvent base = Fixtures.event("hearing-resulted-enforcement.json");

        assertThat(selector.select(new HearingResultedEvent(base.hearing(), null, base.sharedTime(), base.hearingDay())))
                .isEqualTo(new SelectionResult.Skipped(SkipReason.RESHARE_FLAG_MISSING));
    }

    // a case without a prosecution case identifier (or authority code) is not an Enforcement case, and never an error
    @Test
    void case_without_an_identifier_should_not_count_as_enforcement() {
        final HearingResultedEvent base = Fixtures.event("hearing-resulted-enforcement.json");
        final HearingResultedEvent.ProsecutionCase pc = base.hearing().prosecutionCases().getFirst();
        final HearingResultedEvent noIdentifier = withCases(base, List.of(
                new HearingResultedEvent.ProsecutionCase(UUID.randomUUID(), null, pc.defendants()), pc), null);
        final HearingResultedEvent noAuthority = withCases(base, List.of(new HearingResultedEvent.ProsecutionCase(pc.id(),
                new HearingResultedEvent.ProsecutionCaseIdentifier("E012345678", null), pc.defendants())), null);

        assertThat(selector.select(noIdentifier)).isInstanceOfSatisfying(SelectionResult.Selected.class,
                selected -> assertThat(selected.prosecutionCase().id()).isEqualTo(pc.id()));
        assertThat(selector.select(noAuthority)).isEqualTo(new SelectionResult.Skipped(SkipReason.NO_ENFORCEMENT_CASE));
    }

    // R3: only an application linked to the Enforcement case itself takes it out of scope
    @Test
    void application_linked_to_another_case_should_not_skip_the_enforcement_case() {
        final HearingResultedEvent base = Fixtures.event("hearing-resulted-enforcement.json");
        final HearingResultedEvent event = withCases(base, base.hearing().prosecutionCases(), List.of(
                new HearingResultedEvent.CourtApplication(UUID.randomUUID(), List.of(
                        new HearingResultedEvent.CourtApplicationCase(UUID.randomUUID()))),
                new HearingResultedEvent.CourtApplication(UUID.randomUUID(), null)));

        assertThat(selector.select(event)).isInstanceOf(SelectionResult.Selected.class);
    }

    private static HearingResultedEvent withCases(final HearingResultedEvent base, final List<HearingResultedEvent.ProsecutionCase> cases,
                                                  final List<HearingResultedEvent.CourtApplication> applications) {
        return new HearingResultedEvent(new HearingResultedEvent.Hearing(base.hearing().id(), base.hearing().courtCentre(), cases,
                base.hearing().defendantJudicialResults(), applications), false, base.sharedTime(), base.hearingDay());
    }
}
