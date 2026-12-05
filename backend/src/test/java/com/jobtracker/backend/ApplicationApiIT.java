package com.jobtracker.backend;

import com.fasterxml.jackson.databind.JsonNode;
import com.jobtracker.backend.constants.KafkaTopics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

/** The REST API end to end: real HTTP requests, real Postgres. */
class ApplicationApiIT extends IntegrationTest {

    private static final String API = "/api/applications";

    @Autowired TestRestTemplate http;

    @Test
    void createdApplicationCanBeListedAndFetched() {
        String id = create("Acme", "Backend Engineer");

        assertThat(companies(get(API))).containsExactly("Acme");

        JsonNode app = get(API + "/" + id).path("data");
        assertThat(app.path("role").asText()).isEqualTo("Backend Engineer");
        assertThat(app.path("status").asText()).isEqualTo("APPLIED");
        assertThat(app.path("source").asText()).isEqualTo("MANUAL");

        verify(kafkaTemplate).send(eq(KafkaTopics.APPLICATION_CREATED), eq(id), any());
    }

    @Test
    void statusChangesAreRecordedInHistoryInOrder() {
        String id = create("Acme", "Backend Engineer");

        assertThat(put(id, Map.of("status", "ONLINE_TEST")).getStatusCode()).isEqualTo(HttpStatus.OK);
        put(id, Map.of("status", "INTERVIEW"));
        put(id, Map.of("notes", "Spoke to the recruiter")); // no status change: no history row

        JsonNode history = get(API + "/" + id + "/history").path("data");
        assertThat(history).hasSize(2);
        assertThat(history.get(0).path("oldStatus").asText()).isEqualTo("APPLIED");
        assertThat(history.get(0).path("newStatus").asText()).isEqualTo("ONLINE_TEST");
        assertThat(history.get(1).path("oldStatus").asText()).isEqualTo("ONLINE_TEST");
        assertThat(history.get(1).path("newStatus").asText()).isEqualTo("INTERVIEW");
        assertThat(history.get(1).path("changedBy").asText()).isEqualTo("MANUAL");

        verify(kafkaTemplate).send(eq(KafkaTopics.APPLICATION_INTERVIEW), eq(id), any());
    }

    @Test
    void listCanBeFilteredByStatusOrCompany() {
        create("Acme", "Engineer");
        String globex = create("Globex", "Engineer");
        create("Acme Labs", "Engineer");
        put(globex, Map.of("status", "REJECTED"));

        assertThat(companies(get(API + "?status=REJECTED"))).containsExactly("Globex");
        assertThat(companies(get(API + "?company=acme"))).containsExactlyInAnyOrder("Acme", "Acme Labs");
    }

    @Test
    void deleteMovesToTrashAndRestoreBringsItBack() {
        String id = create("Acme", "Engineer");

        http.delete(API + "/" + id);
        assertThat(companies(get(API))).isEmpty();
        assertThat(companies(get(API + "/deleted"))).containsExactly("Acme");

        http.postForEntity(API + "/" + id + "/restore", null, JsonNode.class);
        assertThat(companies(get(API))).containsExactly("Acme");
        assertThat(companies(get(API + "/deleted"))).isEmpty();
    }

    @Test
    void sameApplicationOnTheSameDayIsRejected() {
        create("Acme", "Engineer");

        ResponseEntity<JsonNode> duplicate = post(Map.of("companyName", "ACME", "role", "engineer"));

        assertThat(duplicate.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(duplicate.getBody().path("message").asText()).contains("already exists");
    }

    @Test
    void longNotesAndJobUrlsAreSaved() {
        String notes = "n".repeat(1500);
        String url = "https://www.linkedin.com/jobs/view/123/?" + "trackingId=abcdef&".repeat(25);

        ResponseEntity<JsonNode> created = post(Map.of(
                "companyName", "Acme", "role", "Engineer", "notes", notes, "jobUrl", url));

        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode saved = get(API + "/" + created.getBody().path("data").path("id").asText()).path("data");
        assertThat(saved.path("notes").asText()).hasSize(1500);
        assertThat(saved.path("jobUrl").asText()).isEqualTo(url);
    }

    @Test
    void oversizedInputIsRejectedWithAClearMessage() {
        ResponseEntity<JsonNode> tooLongNotes = post(Map.of(
                "companyName", "Acme", "role", "Engineer", "notes", "n".repeat(12_000)));
        assertThat(tooLongNotes.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(tooLongNotes.getBody().path("message").asText())
                .isEqualTo("notes: Notes must be at most 10,000 characters");

        String id = create("Acme", "Engineer");
        ResponseEntity<JsonNode> tooLongUrl = put(id, Map.of("jobUrl", "https://x.com/?" + "a".repeat(2100)));
        assertThat(tooLongUrl.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(tooLongUrl.getBody().path("message").asText()).startsWith("jobUrl:");
    }

    @Test
    void missingCompanyNameIsRejected() {
        ResponseEntity<JsonNode> response = post(Map.of("role", "Engineer"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().path("message").asText()).startsWith("companyName:");
        verify(kafkaTemplate, org.mockito.Mockito.never()).send(anyString(), anyString(), any());
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private String create(String company, String role) {
        ResponseEntity<JsonNode> response = post(Map.of("companyName", company, "role", role));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return response.getBody().path("data").path("id").asText();
    }

    private ResponseEntity<JsonNode> post(Map<String, String> body) {
        return http.postForEntity(API, body, JsonNode.class);
    }

    private ResponseEntity<JsonNode> put(String id, Map<String, String> body) {
        return http.exchange(API + "/" + id, HttpMethod.PUT, new HttpEntity<>(body), JsonNode.class);
    }

    private JsonNode get(String path) {
        ResponseEntity<JsonNode> response = http.getForEntity(path, JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return response.getBody();
    }

    private static List<String> companies(JsonNode response) {
        List<String> names = new ArrayList<>();
        response.path("data").forEach(app -> names.add(app.path("companyName").asText()));
        return names;
    }
}
