package uk.gov.hmcts.cp.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR;
import static org.springframework.http.HttpStatus.NOT_FOUND;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@ExtendWith(OutputCaptureExtension.class)
class CourtroomOuCodeClientTest {

    private static final String BASE_URL = "http://referencedata.test";
    private static final String CJSCPPUID = "00000000-0000-0000-0000-000000000000";
    private static final String MEDIA_TYPE = "application/vnd.referencedata.query.get.police-opt-courtroom-ou-courtroom-code+json";

    // real STE response for Lavender Hill's Courtroom 01 (B01LY00)
    @Test
    void shouldReturnTheCourtroomOuCode() {
        final UUID roomId = UUID.fromString("9e4932f7-97b2-3010-b942-ddd2624e4dd8");
        final RestClient.Builder builder = RestClient.builder();
        final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(BASE_URL + CourtroomOuCodeClient.COURTROOM_MAPPINGS_PATH + "?courtRoomUuid=" + roomId))
                .andExpect(method(GET))
                .andExpect(header("Accept", MEDIA_TYPE))
                .andExpect(header("CJSCPPUID", CJSCPPUID))
                .andRespond(withSuccess("{\"ouCourtRoomCodes\":[\"B01LY01\"]}", MediaType.parseMediaType(MEDIA_TYPE)));

        assertThat(client(builder).findCourtroomOuCode(roomId)).contains("B01LY01");
        server.verify();
    }

    // as Progression's transformCourtCentre: the first code wins
    @Test
    void shouldReturnTheFirstCodeWhenTheCourtroomMapsToSeveral() {
        final RestClient.Builder builder = RestClient.builder();
        final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(org.hamcrest.Matchers.startsWith(BASE_URL + CourtroomOuCodeClient.COURTROOM_MAPPINGS_PATH + "")))
                .andRespond(withSuccess("{\"ouCourtRoomCodes\":[\"B54MW02\",\"B53DJ03\"]}", MediaType.APPLICATION_JSON));

        assertThat(client(builder).findCourtroomOuCode(UUID.randomUUID())).contains("B54MW02");
    }

    @Test
    void shouldReturnEmptyWhenTheCourtroomHasNoCode() {
        final RestClient.Builder builder = RestClient.builder();
        final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(org.hamcrest.Matchers.startsWith(BASE_URL + CourtroomOuCodeClient.COURTROOM_MAPPINGS_PATH + "")))
                .andRespond(withSuccess("{\"ouCourtRoomCodes\":[]}", MediaType.APPLICATION_JSON));

        assertThat(client(builder).findCourtroomOuCode(UUID.randomUUID())).isEmpty();
    }

    @Test
    void shouldReturnEmptyWhenTheResponseHasNoCodes() {
        final RestClient.Builder builder = RestClient.builder();
        final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(org.hamcrest.Matchers.startsWith(BASE_URL + CourtroomOuCodeClient.COURTROOM_MAPPINGS_PATH + "")))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        assertThat(client(builder).findCourtroomOuCode(UUID.randomUUID())).isEmpty();
    }

    @Test
    void shouldReturnEmptyWhenTheCourtroomIsUnknown() {
        final RestClient.Builder builder = RestClient.builder();
        final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(org.hamcrest.Matchers.startsWith(BASE_URL + CourtroomOuCodeClient.COURTROOM_MAPPINGS_PATH + "")))
                .andRespond(withStatus(NOT_FOUND));

        assertThat(client(builder).findCourtroomOuCode(UUID.randomUUID())).isEmpty();
    }

    @Test
    // feature 008 (FR-003, R6; tasks T058): a 5xx throws, so it is retried, not read as "no mapping"
    void failedLookupShouldThrowAndLogTheStatusButNotTheErrorBody(final CapturedOutput output) {
        final UUID roomId = UUID.randomUUID();
        final RestClient.Builder builder = RestClient.builder();
        final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(org.hamcrest.Matchers.startsWith(BASE_URL + CourtroomOuCodeClient.COURTROOM_MAPPINGS_PATH + "")))
                .andRespond(withStatus(INTERNAL_SERVER_ERROR).body("defendant Edward Harrison"));

        assertThatThrownBy(() -> client(builder).findCourtroomOuCode(roomId)).isInstanceOf(ReferenceDataUnavailableException.class)
                .hasMessageNotContaining("Edward");
        assertThat(output.getAll()).contains(roomId.toString()).contains("HTTP 500").doesNotContain("Edward");
    }

    // feature 008: a 404 means no mapping (the caller falls back to the court centre code), not an outage
    @Test
    void notFoundShouldBeNoMapping() {
        final RestClient.Builder builder = RestClient.builder();
        final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(org.hamcrest.Matchers.startsWith(BASE_URL + CourtroomOuCodeClient.COURTROOM_MAPPINGS_PATH)))
                .andRespond(withStatus(org.springframework.http.HttpStatus.NOT_FOUND));

        assertThat(client(builder).findCourtroomOuCode(UUID.randomUUID())).isEmpty();
    }

    @Test
    void failedLookupWithoutHttpResponseShouldThrowAndLogTheRootCause(final CapturedOutput output) {
        final RestClient.Builder builder = RestClient.builder();
        final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(org.hamcrest.Matchers.startsWith(BASE_URL + CourtroomOuCodeClient.COURTROOM_MAPPINGS_PATH + "")))
                .andRespond(request -> {
                    throw new java.net.ConnectException("Connection refused");
                });

        assertThatThrownBy(() -> client(builder).findCourtroomOuCode(UUID.randomUUID()))
                .isInstanceOf(ReferenceDataUnavailableException.class);
        assertThat(output.getAll()).contains("url=" + BASE_URL + CourtroomOuCodeClient.COURTROOM_MAPPINGS_PATH + "")
                .contains("ResourceAccessException").contains("rootCause=java.net.ConnectException");
    }

    private static CourtroomOuCodeClient client(final RestClient.Builder builder) {
        return new CourtroomOuCodeClient(builder, BASE_URL, CJSCPPUID);
    }

    // ---- Feature 007, added cases (the copied tests above are the gateway's, unchanged) ----

    // null or blank codes in the reply are skipped: the first real code wins, as in the gateway's filter
    @Test
    void shouldSkipNullAndBlankCodes() {
        final RestClient.Builder builder = RestClient.builder();
        final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(org.hamcrest.Matchers.startsWith(BASE_URL + CourtroomOuCodeClient.COURTROOM_MAPPINGS_PATH)))
                .andRespond(withSuccess("{\"ouCourtRoomCodes\":[null,\" \",\"B01LY03\"]}", MediaType.APPLICATION_JSON));

        assertThat(client(builder).findCourtroomOuCode(UUID.randomUUID())).contains("B01LY03");
    }

    @Test
    void shouldReturnEmptyWhenEveryCodeIsNullOrBlank() {
        final RestClient.Builder builder = RestClient.builder();
        final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(org.hamcrest.Matchers.startsWith(BASE_URL + CourtroomOuCodeClient.COURTROOM_MAPPINGS_PATH)))
                .andRespond(withSuccess("{\"ouCourtRoomCodes\":[null,\"\"]}", MediaType.APPLICATION_JSON));

        assertThat(client(builder).findCourtroomOuCode(UUID.randomUUID())).isEmpty();
    }

    // a 200 without a body is no mapping, not a failure
    @Test
    void shouldReturnEmptyWhenTheReplyHasNoBody() {
        final RestClient.Builder builder = RestClient.builder();
        final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(org.hamcrest.Matchers.startsWith(BASE_URL + CourtroomOuCodeClient.COURTROOM_MAPPINGS_PATH)))
                .andRespond(withStatus(org.springframework.http.HttpStatus.OK));

        assertThat(client(builder).findCourtroomOuCode(UUID.randomUUID())).isEmpty();
    }
}
