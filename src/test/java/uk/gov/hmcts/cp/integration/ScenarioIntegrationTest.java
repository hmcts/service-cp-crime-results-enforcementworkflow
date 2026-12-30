package uk.gov.hmcts.cp.integration;

import com.github.tomakehurst.wiremock.client.MappingBuilder;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import uk.gov.hmcts.cp.client.ReferenceDataClient;
import uk.gov.hmcts.cp.entity.EnforcementNotificationEntity;
import uk.gov.hmcts.cp.entity.EnforcementNotificationNowEntity;
import uk.gov.hmcts.cp.entity.FailureKind;
import uk.gov.hmcts.cp.entity.HearingResultSubmissionEntity;
import uk.gov.hmcts.cp.entity.NotificationStatus;
import uk.gov.hmcts.cp.entity.SubmissionStatus;
import uk.gov.hmcts.cp.support.Fixtures;
import uk.gov.hmcts.cp.support.GatewayContract;
import uk.gov.hmcts.cp.support.GobDataEventContract;
import uk.gov.hmcts.cp.support.LibraContract;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;
import static uk.gov.hmcts.cp.support.TempDiagnosticsLogFilter.withoutTempDiagnostics;

/**
 * Runs every scenario folder under {@code src/test/resources/scenarios/} through the whole flow: each event fixture is
 * one share, which the Results query answers and the results-processing Function App notifies (feature 003); reference
 * data and the gateway answer as the scenario says, and the gateway POSTs, the stored rows and the published GOB data
 * events are checked against its expectations (research.md R25). Every request the gateway receives must satisfy both the
 * gateway and the Libra contract, and every stubbed 2xx reply the gateway contract; every GOB data event must satisfy
 * hearing-nows' event schema. New behaviour is covered by adding a folder; the format is described in quickstart.md
 * ("Integration test scenarios").
 */
@ExtendWith(OutputCaptureExtension.class)
class ScenarioIntegrationTest extends EmbeddedBrokerIntegrationTestBase {

    private static final String SCENARIOS = "scenarios";
    private static final String ANY_DEFINITION = "*";
    /** CIMD-4256/CIMD-4456: the single fixed-list endpoint (no by-id filter), matching {@code ReferenceDataClient}'s own path. */
    private static final String FIXED_LIST_PATH = "/referencedata-query-api/query/api/rest/referencedata/fixed-list";
    /** CIMD-4254: the single organisation-units endpoint (no name/address/postcode filter), matching {@code ReferenceDataClient}'s own path. */
    private static final String ORGANISATION_UNITS_PATH = "/referencedata-query-api/query/api/rest/referencedata/organisationunits";
    /**
     * Defendant PII in the enforcement fixture and the fixtures derived from it, and GOB account data: the account number
     * (the defendant's prosecutionAuthorityReference, sent to GOB and published to hearing-nows) and GOB's balance.
     */
    private static final List<String> NEVER_LOGGED = List.of("Edward", "Harrison", "2002-01-10", "QQ123456C", "1 High Street",
            "02079460000", "07700900123", "Tottenham", "ZZTST001101EJ9ZZ", "ZZ25A00001", "PAYROLL0001", "Example Employer Ltd",
            "hr@example.org", "020 7946 0001", "1234567890", "125.5", "accountBalance",
            // CIMD-4248/CIMD-4832: the organisation defendant fixture's own PII (name, address, phone - the
            // literal legalEntityDefendant.organisation payload attached to CIMD-4832)
            "ABC Trading Company Ltd", "ABC Business Centre", "Unit 10", "Industrial Estate", "Croydon", "Surrey",
            "CR0 4WZ", "02099887766",
            // feature 004 (CIMD-4251, FR-014): the payment terms fixtures' amounts and dates (analysis L1)
            "487.13", "2500.37", "2,500.37", "73.61", "2031-03-07", "2031-04-11", "2031-05-16");
    // strict, so a mistyped field in a scenario fails the test instead of being ignored
    private static final ObjectMapper SCENARIO_MAPPER = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    @Autowired
    private ReferenceDataClient referenceDataClient;

    /** contracts/parked-job.md: one share's parked job, by its notification id. */
    private static final String RESTART_PARKED_JOB = "UPDATE jobs SET assigned_task_start_time = now(), worker_id = NULL,"
            + " worker_lock_time = NULL WHERE job_data::jsonb ->> 'notificationId' = ? AND assigned_task_start_time = '2050-01-01T00:00:00Z'";

    private static final String GATEWAY_SEQUENCE = "gateway replies";
    private static final String THEN = "then";

    static Stream<Named<Path>> scenarios() throws IOException, URISyntaxException {
        final URL root = ScenarioIntegrationTest.class.getClassLoader().getResource(SCENARIOS);
        assertThat(root).as("src/test/resources/" + SCENARIOS).isNotNull();
        try (Stream<Path> folders = Files.list(Path.of(root.toURI()))) {
            final List<Path> sorted = folders.filter(Files::isDirectory).sorted().toList();
            assertThat(sorted).as("scenario folders").isNotEmpty();
            return sorted.stream().map(folder -> Named.of(folder.getFileName().toString(), folder));
        }
    }

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbc;

    @ParameterizedTest(name = "{0}")
    @MethodSource("scenarios")
    void scenario(final Path folder, final CapturedOutput output) {
        final Scenario scenario = read(folder.resolve("scenario.json"));
        STUBS.resetAll();
        referenceDataClient.clearCache();
        scenario.referenceData().forEach(ScenarioIntegrationTest::stubReferenceData);
        scenario.courtrooms().forEach(ScenarioIntegrationTest::stubCourtroomOuCode);
        scenario.courtCentres().forEach(ScenarioIntegrationTest::stubCourtCentre);
        if (!scenario.fixedLists().isEmpty()) {
            stubFixedLists(scenario.fixedLists());
        }
        if (!scenario.organisationUnits().isEmpty()) {
            stubOrganisationUnits(scenario.organisationUnits());
        }
        if (scenario.gateway() != null) {
            stubGatewayReply(scenario.gateway());
        }
        publishedGobDataEvents(); // nothing left over from an earlier test

        // one notification per share, in order; the same fixture again is the same notification again (a repeat)
        List<EnforcementNotificationEntity> notifications = scenario.eventsInOrder().stream()
                .map(event -> awaitFinal(notifyShare(event, folder.getFileName() + "/" + event))).toList();
        if (scenario.restart() != null) {
            notifications = restartParked(scenario.restart(), notifications);
        }

        final Expected expected = scenario.expected();
        final List<LoggedRequest> posts = STUBS.findAll(postRequestedFor(urlEqualTo(GATEWAY_PATH)));
        assertThat(posts).as("gateway POSTs").hasSize(expected.gatewayPosts());
        posts.forEach(post -> assertRequestMeetsContracts(post.getBodyAsString()));
        // several shares (feature 002): exactly these GOB result codes in each request, in the order received
        if (!expected.resultCodesPerPost().isEmpty()) {
            assertThat(posts.stream().map(post -> resultCodesOf(post.getBodyAsString())).toList()).as("result codes per gateway POST")
                    .isEqualTo(expected.resultCodesPerPost());
        }
        final Path expectedRequest = folder.resolve("expected-request.json");
        if (Files.exists(expectedRequest)) {
            assertThat(posts).singleElement().satisfies(post -> assertMatches(expectedRequest, post));
        }
        // several shares: expected-request-1.json, expected-request-2.json, ... in the order the gateway received them
        for (int i = 1; Files.exists(folder.resolve("expected-request-" + i + ".json")); i++) {
            assertMatches(folder.resolve("expected-request-" + i + ".json"), posts.get(i - 1));
        }
        final List<String> events = publishedGobDataEvents();
        assertPublished(expected.published(), events);
        // every share ends in a final state of its own; none is left as a stored failure unless the scenario expects one
        // (feature 008: a parked share), and each published event belongs to exactly one PUBLISHED notification
        if (!expected.notificationStatuses().contains(NotificationStatus.STORED_FAILURE)) {
            assertThat(notifications).as("notifications").noneMatch(n -> n.getStatus() == NotificationStatus.STORED_FAILURE);
        }
        if (!expected.notificationFailureKinds().isEmpty()) {
            assertThat(notifications.stream().map(EnforcementNotificationEntity::getFailureKind).toList())
                    .as("notification failure kinds").isEqualTo(expected.notificationFailureKinds());
        }
        // feature 003 data-model: each share's notification ends in the expected final state, in the order sent
        if (!expected.notificationStatuses().isEmpty()) {
            assertThat(notifications.stream().map(EnforcementNotificationEntity::getStatus).toList()).as("notification final states")
                    .isEqualTo(expected.notificationStatuses());
        }
        assertThat(notifications.stream().map(EnforcementNotificationEntity::getId).distinct()
                .filter(id -> notification(id).getStatus() == NotificationStatus.PUBLISHED).count())
                .as("PUBLISHED notifications").isEqualTo(events.size());
        assertEachEventBelongsToItsOwnNotification(events, notifications);
        if (expected.statuses().isEmpty()) {
            assertRow(expected);
        } else {
            assertThat(repository.findAll().stream().sorted(Comparator.comparing(HearingResultSubmissionEntity::getCreatedAt))
                    .map(HearingResultSubmissionEntity::getStatus).toList()).as("stored rows' statuses").isEqualTo(expected.statuses());
        }
        // FR-017: the fixtures' defendant PII is never logged, whatever the outcome
        Stream.concat(NEVER_LOGGED.stream(), expected.logMustNotContain().stream())
                .forEach(text -> assertThat(withoutTempDiagnostics(output.getAll())).as("log").doesNotContain(text));
        expected.logMustContain().forEach(text -> assertThat(withoutTempDiagnostics(output.getAll())).as("log").contains(text));
    }

    /**
     * Each published event carries the request ids of exactly one PUBLISHED notification of this scenario, with that
     * notification's master defendant, and no two events carry the same notification's request ids.
     */
    private void assertEachEventBelongsToItsOwnNotification(final List<String> events, final List<EnforcementNotificationEntity> notifications) {
        final List<UUID> scenarioNotifications = notifications.stream().map(EnforcementNotificationEntity::getId).toList();
        final List<UUID> owners = events.stream().map(event -> {
            final JsonNode nows = Fixtures.MAPPER.readTree(event).path("nows");
            final List<UUID> requestIds = nows.valueStream().map(now -> UUID.fromString(now.path("requestId").asString())).toList();
            final List<EnforcementNotificationNowEntity> stored = notificationNowRepository.findByRequestIdIn(requestIds);
            assertThat(stored).as("stored NOW requests of the event's request ids").hasSize(requestIds.size());
            final UUID owner = stored.getFirst().getNotificationId();
            assertThat(stored).as("one notification per event").allSatisfy(now -> assertThat(now.getNotificationId()).isEqualTo(owner));
            assertThat(scenarioNotifications).as("the event's notification is one of the scenario's").contains(owner);
            assertThat(notification(owner).getStatus()).as("the event's notification status").isEqualTo(NotificationStatus.PUBLISHED);
            nows.valueStream().forEach(now -> assertThat(now.path("masterDefendantId").asString()).as("event masterDefendantId")
                    .isEqualTo(stored.stream().filter(s -> s.getRequestId().toString().equals(now.path("requestId").asString()))
                            .findFirst().orElseThrow().getMasterDefendantId().toString()));
            return owner;
        }).toList();
        assertThat(owners).as("notifications of the published events").doesNotHaveDuplicates();
    }

    private static void assertMatches(final Path expectedRequest, final LoggedRequest post) {
        assertThat(equalToJson(readString(expectedRequest), true, false).match(post.getBodyAsString()).isExactMatch())
                .as("request equals " + expectedRequest.getFileName()).isTrue();
    }

    /** Feature 003: GOB data events published to hearing-nows; absent expectation = none. Each must satisfy hearing-nows' schema. */
    private static void assertPublished(final Published expected, final List<String> events) {
        assertThat(events).as("GOB data events").hasSize(expected == null ? 0 : expected.events());
        events.forEach(event -> assertThat(GobDataEventContract.violations(event)).as("hearing-nows event contract violations").isEmpty());
        events.forEach(event -> assertThat(Fixtures.MAPPER.readTree(event).path("_metadata").path("name").asString())
                .as("_metadata.name").isEqualTo(GOB_DATA_EVENT));
        if (expected != null && !expected.sharedTimePerEvent().isEmpty()) {
            assertThat(events.stream().map(event -> Instant.parse(Fixtures.MAPPER.readTree(event).path("sharedTime").asString())).toList())
                    .as("event sharedTime per event").isEqualTo(expected.sharedTimePerEvent().stream().map(Instant::parse).toList());
        }
        if (expected != null && !expected.gobDataReusedPerEvent().isEmpty()) {
            assertThat(events.stream().map(event -> Fixtures.MAPPER.readTree(event).path("gobDataReused").asBoolean()).toList())
                    .as("event gobDataReused per event").isEqualTo(expected.gobDataReusedPerEvent());
        }
        if (expected != null && expected.gobDataReused() != null) {
            assertThat(events).as("event gobDataReused").allSatisfy(event -> assertThat(
                    Fixtures.MAPPER.readTree(event).path("gobDataReused").asBoolean()).isEqualTo(expected.gobDataReused()));
        }
    }

    private void assertRow(final Expected expected) {
        final List<HearingResultSubmissionEntity> rows = repository.findAll();
        if (expected.status() == null) {
            assertThat(rows).as("stored rows").isEmpty();
            return;
        }
        assertThat(rows).as("stored rows").singleElement().satisfies(row -> {
            assertThat(row.getStatus()).as("status").isEqualTo(expected.status());
            assertThat(row.getHttpStatus()).as("http_status").isEqualTo(expected.httpStatus());
            if (expected.errorDetail() != null) {
                assertThat(row.getErrorDetail()).as("error_detail").isEqualTo(expected.errorDetail());
            } else if (expected.errorDetailStartsWith() != null) {
                assertThat(row.getErrorDetail()).as("error_detail").startsWith(expected.errorDetailStartsWith());
            } else {
                assertThat(row.getErrorDetail()).as("error_detail").isNull();
            }
            // the request is stored exactly when it was sent to the gateway
            assertThat(row.getRequestPayload() != null).as("request_payload stored").isEqualTo(expected.gatewayPosts() > 0);
            if (expected.attemptCount() != null) {
                assertThat(row.getAttemptCount()).as("attempt_count").isEqualTo(expected.attemptCount());
            }
            assertThat(row.getFailureKind()).as("failure_kind").isEqualTo(expected.failureKind());
            expected.responsePayloadContains().forEach(text -> assertThat(row.getResponsePayload()).as("response_payload").contains(text));
        });
    }

    private static List<String> resultCodesOf(final String body) {
        return Fixtures.MAPPER.readTree(body).path("results").valueStream().map(result -> result.path("resultCode").asString()).toList();
    }

    private static void assertRequestMeetsContracts(final String body) {
        assertThat(GatewayContract.hearingResultedRequestViolations(body)).as("gateway contract violations").isEmpty();
        assertThat(LibraContract.hearingResultedRequestViolations(body)).as("Libra contract violations").isEmpty();
    }

    /**
     * A shortCode (text) answers 200 with just {@code {id, shortCode}}; {@code {"status": N}} answers with that
     * status; any other object answers 200 with that object's own {@code shortCode}, {@code resultDefinitionGroup},
     * {@code enforcerCode} and {@code prompts} (CIMD-4256), whichever of those it gives. Key "*" matches any definition.
     */
    private static void stubReferenceData(final String definitionId, final JsonNode answer) {
        final MappingBuilder request = ANY_DEFINITION.equals(definitionId)
                ? get(urlPathMatching(DEFINITIONS + ".*")).atPriority(10)
                : get(urlPathEqualTo(DEFINITIONS + definitionId)).atPriority(1);
        final ResponseDefinitionBuilder response = answer.isString()
                ? aResponse().withStatus(200).withHeader("Content-Type", "application/vnd.referencedata.get-result-definition+json")
                        .withBody("{\"id\":\"" + definitionId + "\",\"shortCode\":\"" + answer.asString() + "\"}")
                : answer.has("status") ? aResponse().withStatus(answer.path("status").asInt())
                        : aResponse().withStatus(200).withHeader("Content-Type", "application/vnd.referencedata.get-result-definition+json")
                                .withBody(resultDefinitionBody(definitionId, answer));
        STUBS.stubFor(request.willReturn(response));
    }

    /** CIMD-4256/R21: {@code {id, shortCode, libraCode?, resultDefinitionGroup?, enforcerCode?, prompts?: [{reference, fixedListId}]}}. */
    private static String resultDefinitionBody(final String definitionId, final JsonNode definition) {
        final StringBuilder body = new StringBuilder("{\"id\":\"").append(definitionId).append('"');
        if (definition.has("shortCode")) {
            body.append(",\"shortCode\":\"").append(definition.path("shortCode").asString()).append('"');
        }
        if (definition.has("libraCode")) {
            body.append(",\"libraCode\":\"").append(definition.path("libraCode").asString()).append('"');
        }
        if (definition.has("resultDefinitionGroup")) {
            body.append(",\"resultDefinitionGroup\":\"").append(definition.path("resultDefinitionGroup").asString()).append('"');
        }
        if (definition.has("enforcerCode")) {
            body.append(",\"enforcerCode\":\"").append(definition.path("enforcerCode").asString()).append('"');
        }
        if (definition.has("prompts")) {
            final String prompts = definition.path("prompts").valueStream()
                    .map(prompt -> "{\"reference\":\"" + prompt.path("reference").asString() + "\",\"fixedListId\":\""
                            + prompt.path("fixedListId").asString() + "\"}")
                    .collect(java.util.stream.Collectors.joining(","));
            body.append(",\"prompts\":[").append(prompts).append(']');
        }
        return body.append('}').toString();
    }

    /**
     * CIMD-4256/CIMD-4456: the one {@code /fixed-list} endpoint answers with every fixed list the scenario gives
     * (there is no by-id filter server-side, so every lookup reads the whole collection and matches client-side).
     */
    private static void stubFixedLists(final Map<String, JsonNode> fixedLists) {
        final String collection = fixedLists.entrySet().stream()
                .map(entry -> "{\"id\":\"" + entry.getKey() + "\",\"elements\":[" + elementsOf(entry.getValue()) + "]}")
                .collect(java.util.stream.Collectors.joining(","));
        STUBS.stubFor(get(urlPathEqualTo(FIXED_LIST_PATH))
                .withHeader("Accept", equalTo("application/vnd.referencedata.get-all-fixed-list+json"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/vnd.referencedata.get-all-fixed-list+json")
                        .withBody("{\"fixedListCollection\":[" + collection + "]}")));
    }

    private static String elementsOf(final JsonNode elements) {
        return elements.valueStream()
                .map(element -> "{\"code\":\"" + element.path("code").asString() + "\",\"value\":\"" + element.path("value").asString() + "\"}")
                .collect(java.util.stream.Collectors.joining(","));
    }

    /**
     * CIMD-4254: the one {@code /organisationunits} endpoint answers with every organisation unit the scenario gives
     * (there is no name/address/postcode filter server-side, so every lookup reads the whole collection and matches
     * client-side). Each unit is {@code {oucodeL3Name, address1, address2, postcode, lja}}.
     */
    private static void stubOrganisationUnits(final List<JsonNode> organisationUnits) {
        final String collection = organisationUnits.stream()
                .map(unit -> "{\"oucodeL3Name\":\"" + unit.path("oucodeL3Name").asString() + "\",\"address1\":\""
                        + unit.path("address1").asString() + "\",\"address2\":\"" + unit.path("address2").asString()
                        + "\",\"postcode\":\"" + unit.path("postcode").asString() + "\",\"lja\":\"" + unit.path("lja").asString() + "\"}")
                .collect(java.util.stream.Collectors.joining(","));
        STUBS.stubFor(get(urlPathEqualTo(ORGANISATION_UNITS_PATH))
                .withHeader("Accept", equalTo("application/vnd.referencedata.query.organisationunits+json"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/vnd.referencedata.query.organisationunits+json")
                        .withBody("{\"organisationunits\":[" + collection + "]}")));
    }

    /** CIMD-4667: a courtroom's OU code (text) answers 200; {@code {"status": N}} answers with that status; unlisted rooms 404. */
    private static void stubCourtroomOuCode(final String roomId, final JsonNode answer) {
        final ResponseDefinitionBuilder response = answer.isString()
                ? aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/vnd.referencedata.query.get.police-opt-courtroom-ou-courtroom-code+json")
                        .withBody("{\"ouCourtRoomCodes\":[\"" + answer.asString() + "\"]}")
                : aResponse().withStatus(answer.path("status").asInt());
        STUBS.stubFor(get(urlPathEqualTo(COURTROOM_MAPPINGS)).withQueryParam("courtRoomUuid", equalTo(roomId)).willReturn(response));
    }

    /**
     * CIMD-4668: a court centre found by its courthouse name ({@code {"id", "oucode", "courtrooms": {name: id}}}) answers 200 to
     * the name query and lists its courtrooms by its id; unlisted names answer 404.
     */
    private static void stubCourtCentre(final String courthouseName, final JsonNode centre) {
        final String id = centre.path("id").asString();
        final String oucode = centre.path("oucode").asString();
        STUBS.stubFor(get(urlPathEqualTo(COURTROOMS)).withQueryParam("ouCourtRoomName", equalTo(courthouseName))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody("{\"id\":\"" + id + "\",\"oucode\":\"" + oucode + "\",\"oucodeL3Name\":\"" + courthouseName + "\"}")));
        final String rooms = centre.path("courtrooms").properties().stream()
                .map(room -> "{\"id\":\"" + room.getValue().asString() + "\",\"courtroomId\":1,\"courtroomName\":\"" + room.getKey()
                        + "\",\"venueName\":\"" + courthouseName + "\"}")
                .collect(java.util.stream.Collectors.joining(","));
        STUBS.stubFor(get(urlPathEqualTo(COURTROOMS)).withQueryParam("courtCentreId", equalTo(id))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody("{\"organisationunits\":[{\"id\":\"" + id + "\",\"oucode\":\"" + oucode + "\",\"courtrooms\":[" + rooms + "]}]}")));
    }

    /**
     * Feature 008 (Q4, R10): every share is parked; the gateway answers as {@code restart.gateway} says, and support
     * restarts the shares one after the other, in the order they were shared (contracts/parked-job.md, by the share's id
     * in the job data), each awaited until it is no longer parked. A restarted job runs once (T2), so a reshare is
     * restarted after its first share.
     */
    private List<EnforcementNotificationEntity> restartParked(final Restart restart, final List<EnforcementNotificationEntity> parked) {
        assertThat(parked).as("parked before the restart").allMatch(n -> n.getStatus() == NotificationStatus.STORED_FAILURE);
        if (restart.gateway() != null) {
            STUBS.stubFor(post(urlEqualTo(GATEWAY_PATH)).willReturn(gatewayAnswer(restart.gateway())));
        }
        for (final UUID id : parked.stream().map(EnforcementNotificationEntity::getId).distinct().toList()) {
            assertThat(jdbc.update(RESTART_PARKED_JOB, id.toString())).as("parked job of " + id + " restarted").isEqualTo(1);
            org.awaitility.Awaitility.await().atMost(PROCESSING_TIMEOUT).until(() -> notification(id).getStatus() != NotificationStatus.STORED_FAILURE
                    && notification(id).getStatus().isFinal());
        }
        return parked.stream().map(n -> notification(n.getId())).toList();
    }

    /** One reply for every POST, or (feature 008) the first reply once and {@code then} for every later POST. */
    private static void stubGatewayReply(final GatewayReply reply) {
        if (reply.then() == null) {
            STUBS.stubFor(post(urlEqualTo(GATEWAY_PATH)).willReturn(gatewayAnswer(reply)));
        } else {
            STUBS.stubFor(post(urlEqualTo(GATEWAY_PATH)).inScenario(GATEWAY_SEQUENCE).whenScenarioStateIs(com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED)
                    .willReturn(gatewayAnswer(reply)).willSetStateTo(THEN));
            STUBS.stubFor(post(urlEqualTo(GATEWAY_PATH)).inScenario(GATEWAY_SEQUENCE).whenScenarioStateIs(THEN)
                    .willReturn(gatewayAnswer(reply.then())));
        }
    }

    private static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder gatewayAnswer(final GatewayReply reply) {
        final String body = reply.bodyText() != null ? reply.bodyText() : Fixtures.MAPPER.writeValueAsString(reply.body());
        if (reply.status() / 100 == 2 && reply.body() != null) {
            assertThat(GatewayContract.hearingResultedResponseViolations(body)).as("stubbed reply violates the gateway contract").isEmpty();
        } else if (reply.body() != null) {
            // feature 008: a failure answer is the gateway's ErrorResponse, with its code and message
            assertThat(GatewayContract.errorResponseViolations(body)).as("stubbed error violates the gateway contract").isEmpty();
            assertThat(reply.body().has("error") && reply.body().has("message")).as("stubbed error has its code and message").isTrue();
        }
        return aResponse().withStatus(reply.status()).withHeader("Content-Type", "application/json").withBody(body)
                .withFixedDelay(reply.delayMs());
    }

    private static Scenario read(final Path file) {
        return SCENARIO_MAPPER.readValue(readString(file), Scenario.class);
    }

    private static String readString(final Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * One scenario.json.
     *
     * @param event         event fixture on the test classpath, e.g. {@code events/hearing-resulted-enforcement.json}: one
     *                      share's results, notified once
     * @param events        instead of {@code event}: shares notified in order (the same fixture twice is a repeated
     *                      notification, or a first share then a reshare)
     * @param referenceData result type id (or "*") → shortCode, or {@code {"status": N}}; unlisted ids answer 404
     * @param courtrooms    courtroom id → its OU code, or {@code {"status": N}}; unlisted rooms answer 404 (CIMD-4667)
     * @param courtCentres  courthouse name → {@code {"id", "oucode", "courtrooms": {name: id}}}; unlisted names answer 404 (CIMD-4668)
     * @param fixedLists    fixed-list id → its {@code elements}, each {@code {code, value}} (CIMD-4256/CIMD-4456)
     * @param organisationUnits a TFOOUT result's destination court(s), each {@code {oucodeL3Name, address1, address2,
     *                      postcode, lja}} (CIMD-4254); unmatched courthouse details give no transferLjaCode
     * @param gateway       the gateway's reply; omitted when the scenario must not reach the gateway
     * @param restart       feature 008: every share is parked, then support restarts them; {@code expected} is the state after
     */
    private record Scenario(String description, String event, List<String> events, Map<String, JsonNode> referenceData,
                            Map<String, JsonNode> courtrooms, Map<String, JsonNode> courtCentres, Map<String, JsonNode> fixedLists,
                            List<JsonNode> organisationUnits, GatewayReply gateway, Restart restart, Expected expected) {
        Scenario {
            if ((event == null) == (events == null)) {
                throw new IllegalArgumentException("give exactly one of event and events");
            }
            referenceData = referenceData == null ? Map.of() : referenceData;
            courtrooms = courtrooms == null ? Map.of() : courtrooms;
            courtCentres = courtCentres == null ? Map.of() : courtCentres;
            fixedLists = fixedLists == null ? Map.of() : fixedLists;
            organisationUnits = organisationUnits == null ? List.of() : organisationUnits;
        }

        List<String> eventsInOrder() {
            return events == null ? List.of(event) : events;
        }
    }

    /** Feature 008: a restart of every parked share by support; {@code gateway} is the gateway's reply from then on. */
    private record Restart(GatewayReply gateway) {
    }

    /**
     * {@code body} is JSON; {@code bodyText} is sent as-is (e.g. a reply that isn't JSON). {@code then}: the reply to every
     * later POST (feature 008: e.g. not delivered once, then accepted).
     */
    private record GatewayReply(int status, JsonNode body, String bodyText, Integer delayMs, GatewayReply then) {
        GatewayReply {
            delayMs = delayMs == null ? 0 : delayMs;
        }
    }

    /**
     * What the scenario must leave behind. {@code status} null means no row. {@code httpStatus} and the
     * error detail are always checked (absent = null); give {@code errorDetail} or {@code errorDetailStartsWith}.
     * {@code statuses} instead of {@code status}: the statuses of several rows (several shares), oldest first.
     * {@code resultCodesPerPost}: the GOB result codes of each gateway POST, in order (several shares).
     * {@code published}: the GOB data events to hearing-nows (feature 003); absent = none.
     * Feature 008: {@code failureKind} of the row (always checked, absent = null), {@code attemptCount} (checked when
     * given) and {@code notificationFailureKinds} of each share's notification (checked when given).
     */
    private record Expected(int gatewayPosts, SubmissionStatus status, List<SubmissionStatus> statuses, Integer httpStatus,
                            String errorDetail, String errorDetailStartsWith, List<String> responsePayloadContains,
                            List<String> logMustNotContain, List<String> logMustContain, List<List<String>> resultCodesPerPost,
                            Published published, List<NotificationStatus> notificationStatuses, FailureKind failureKind,
                            Integer attemptCount, List<FailureKind> notificationFailureKinds) {
        Expected {
            notificationStatuses = notificationStatuses == null ? List.of() : notificationStatuses;
            notificationFailureKinds = notificationFailureKinds == null ? List.of() : notificationFailureKinds;
            statuses = statuses == null ? List.of() : statuses;
            resultCodesPerPost = resultCodesPerPost == null ? List.of() : resultCodesPerPost;
            responsePayloadContains = responsePayloadContains == null ? List.of() : responsePayloadContains;
            logMustNotContain = logMustNotContain == null ? List.of() : logMustNotContain;
            logMustContain = logMustContain == null ? List.of() : logMustContain;
        }
    }

    /**
     * GOB data events to hearing-nows (feature 003): how many, and their {@code gobDataReused} flag (for all of them, or per
     * event in order) and {@code sharedTime} per event (the share time of the submission whose GOB data is published).
     */
    private record Published(int events, Boolean gobDataReused, List<Boolean> gobDataReusedPerEvent, List<String> sharedTimePerEvent) {
        Published {
            gobDataReusedPerEvent = gobDataReusedPerEvent == null ? List.of() : gobDataReusedPerEvent;
            sharedTimePerEvent = sharedTimePerEvent == null ? List.of() : sharedTimePerEvent;
        }
    }
}
