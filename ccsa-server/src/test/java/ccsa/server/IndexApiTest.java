package ccsa.server;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** "Re-index now" over a small config directory, its SSE stream, the run list and the drift. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class IndexApiTest {

  static final Path HOME = ApiSkeletonTest.tempHome();
  static final Path CONFIG = ApiSkeletonTest.tempHome();

  private static final ObjectMapper JSON = new ObjectMapper();

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry registry) throws IOException {
    Path project = Files.createDirectories(CONFIG.resolve("projects/-tmp-proj"));
    String line =
        "{\"type\":\"user\",\"uuid\":\"u1\",\"sessionId\":\"sess-index-1\",\"version\":\"9.9.9\","
            + "\"timestamp\":\"2026-12-20T11:00:00Z\",\"brandNewField\":1,"
            + "\"message\":{\"role\":\"user\",\"content\":\"hello\"}}\n";
    Files.writeString(project.resolve("sess-index-1.jsonl"), line, StandardCharsets.UTF_8);
    registry.add("ccsa.home", () -> HOME.toString());
    registry.add("ccsa.config-dir", () -> CONFIG.toString());
  }

  @Autowired TestRestTemplate rest;

  @Test
  void reindexRecordsARunWithItsDrift() throws Exception {
    ResponseEntity<String> started = rest.postForEntity("/api/v1/index/run", null, String.class);
    assertThat(started.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
    long jobId = JSON.readTree(started.getBody()).get("id").asLong();

    // The stream completes when the job ends.
    String events = rest.getForObject("/api/v1/jobs/" + jobId + "/events", String.class);
    assertThat(events).contains("SUCCEEDED");
    JsonNode job = get("/api/v1/jobs/" + jobId);
    assertThat(job.get("progress").asLong()).isEqualTo(1);
    assertThat(job.get("total").asLong()).isEqualTo(1);
    assertThat(get("/api/v1/jobs")).isEmpty();

    JsonNode run = get("/api/v1/index/runs").get(0);
    assertThat(run.get("files").asInt()).isEqualTo(1);
    assertThat(run.get("entries").asLong()).isEqualTo(1);
    assertThat(run.get("driftCount").asInt()).isEqualTo(1);

    JsonNode finding =
        get("/api/v1/index/runs/" + run.get("id").asLong() + "/drift").get("findings").get(0);
    assertThat(finding.get("version").asText()).isEqualTo("9.9.9");
    assertThat(finding.get("name").asText()).isEqualTo("user.brandNewField");
  }

  @Test
  void driftOfAnUnknownRunIsNotFound() {
    ResponseEntity<String> r = rest.getForEntity("/api/v1/index/runs/999999/drift", String.class);
    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
  }

  @Test
  void extractsAreListed() throws Exception {
    JsonNode list = get("/api/v1/extracts");
    assertThat(list.get(0).get("id").asText()).isEqualTo("E01");
    assertThat(list.get(0).get("title").asText()).isEqualTo("Session summary");
  }

  private JsonNode get(String path) throws IOException {
    return JSON.readTree(rest.getForObject(path, String.class));
  }
}
