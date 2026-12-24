package ccsa.server;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.store.Database;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Secret redaction on the timeline and CSV export, with redaction enabled (the default). */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RedactionApiTest {

  static final String FAKE_KEY = "sk-ant-api03-FAKEFAKEFAKEFAKEFAKE0123456789";
  static final String SESSION = "sess-redaction-1";
  static final Path HOME = tempHome();

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry registry) {
    registry.add("ccsa.home", () -> HOME.toString());
    registry.add("ccsa.redaction.extra-patterns[0]", () -> "acme-[0-9]{4}");
  }

  @Autowired TestRestTemplate rest;
  @Autowired Database db;
  @Autowired ObjectMapper mapper;

  @BeforeAll
  void seedSession() throws SQLException {
    try (Connection c = db.dataSource().getConnection()) {
      try (PreparedStatement ps =
          c.prepareStatement(
              "MERGE INTO session (session_id, turns) KEY (session_id) VALUES (?, 1)")) {
        ps.setString(1, SESSION);
        ps.executeUpdate();
      }
      try (PreparedStatement ps =
          c.prepareStatement(
              "INSERT INTO prompt (session_id, entry_uuid, ts, text, length) VALUES (?, ?, ?, ?, ?)")) {
        ps.setString(1, SESSION);
        ps.setString(2, "uuid-prompt-1");
        ps.setObject(3, OffsetDateTime.parse("2026-12-20T10:00:00Z"));
        ps.setString(4, "deploy with " + FAKE_KEY + " and ticket acme-4242");
        ps.setInt(5, 60);
        ps.executeUpdate();
      }
      try (PreparedStatement ps =
          c.prepareStatement(
              "INSERT INTO tool_call (session_id, tool_use_id, entry_uuid, tool, status, input, ts)"
                  + " VALUES (?, ?, ?, ?, ?, ? FORMAT JSON, ?)")) {
        ps.setString(1, SESSION);
        ps.setString(2, "toolu_1");
        ps.setString(3, "uuid-tool-1");
        ps.setString(4, "Bash");
        ps.setString(5, "ok");
        ps.setString(6, "{\"command\":\"curl -H 'Authorization: Bearer abcdefgh12345678' x\"}");
        ps.setObject(7, OffsetDateTime.parse("2026-12-20T10:00:05Z"));
        ps.executeUpdate();
      }
    }
  }

  @Test
  void timelineMasksTheKeyInPrompts() {
    ResponseEntity<String> r =
        rest.getForEntity("/api/v1/sessions/" + SESSION + "/timeline", String.class);

    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(r.getBody())
        .contains("\"kind\":\"prompt\"")
        .contains("<REDACTED:token>")
        .contains("<REDACTED:custom>")
        .doesNotContain("FAKEFAKE")
        .doesNotContain("abcdefgh12345678")
        .contains("\"redacted\":true");
  }

  @Test
  void csvExportMasksTheKeyAndSaysSo() {
    ResponseEntity<String> r =
        rest.getForEntity(
            "/api/v1/sessions/" + SESSION + "/timeline/export?format=csv", String.class);

    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(r.getHeaders().getFirst("X-Ccsa-Redaction")).isEqualTo("enabled");
    assertThat(r.getBody())
        .startsWith(
            "kind,ts,session_id,agent_id,entry_uuid,tool_use_id,tool,text,input,error_head\n")
        .contains("<REDACTED:token>")
        .doesNotContain("FAKEFAKE")
        .doesNotContain("abcdefgh12345678");
  }

  @Test
  void extractRowsHaveTheToolInputAsMaskedJsonText() throws IOException {
    HttpHeaders headers = new HttpHeaders();
    headers.setContentType(MediaType.APPLICATION_JSON);
    ResponseEntity<String> query =
        rest.postForEntity(
            "/api/v1/extracts/E03/query",
            new HttpEntity<>("{\"startRow\":0,\"endRow\":10}", headers),
            String.class);
    ResponseEntity<String> session =
        rest.getForEntity("/api/v1/sessions/" + SESSION + "/extracts/E03", String.class);
    ResponseEntity<String> json =
        rest.getForEntity("/api/v1/extracts/E03/export?format=json", String.class);

    assertMaskedInput(mapper.readTree(query.getBody()).path("rows").path(0));
    assertMaskedInput(mapper.readTree(session.getBody()).path("rows").path(0));
    assertMaskedInput(mapper.readTree(json.getBody()).path(0));
  }

  @Test
  void extractCsvExportHasTheToolInputAsMaskedJsonText() {
    ResponseEntity<String> r =
        rest.getForEntity("/api/v1/extracts/E03/export?format=csv", String.class);

    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(r.getBody())
        .contains("\"{\"\"command\"\":\"\"curl -H ")
        .contains("<REDACTED:")
        .doesNotContain("abcdefgh12345678");
  }

  /** The input is JSON text, not base64 of it, and its bearer token is masked. */
  private void assertMaskedInput(JsonNode row) throws IOException {
    String input = row.path("input").asText();
    assertThat(input).startsWith("{\"command\":").doesNotContain("abcdefgh12345678");
    assertThat(mapper.readTree(input).path("command").asText())
        .startsWith("curl -H ")
        .contains("<REDACTED:");
  }

  @Test
  void unknownSessionIsNotFound() {
    ResponseEntity<String> r = rest.getForEntity("/api/v1/sessions/nope/timeline", String.class);

    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
  }

  @Test
  void unsupportedExportFormatIsBadRequest() {
    ResponseEntity<String> r =
        rest.getForEntity(
            "/api/v1/sessions/" + SESSION + "/timeline/export?format=xlsx", String.class);

    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
  }

  @Test
  void settingsReportRedactionAndThinkingState() {
    ResponseEntity<String> r = rest.getForEntity("/api/v1/settings", String.class);

    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(r.getBody())
        .contains("\"enabled\":true")
        .contains("\"anthropic-key\"")
        .contains("\"custom-1\"")
        .contains("\"extraPatterns\":1")
        .contains("\"showThinking\":false");
  }

  @Test
  void indexStatusReportsSessionCountAndRedactionMatchesPerRule() {
    rest.getForEntity("/api/v1/sessions/" + SESSION + "/timeline", String.class);

    ResponseEntity<String> r = rest.getForEntity("/api/v1/index/status", String.class);

    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(r.getBody())
        .contains("\"sessionCount\":")
        .contains("\"enabled\":true")
        .contains("\"matchesPerRule\":{")
        .contains("\"anthropic-key\":")
        .contains("\"custom-1\":");
    assertThat(r.getBody()).doesNotContain("\"totalMatches\":0,");
  }

  static Path tempHome() {
    try {
      return Files.createTempDirectory("ccsa-redaction-test");
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
