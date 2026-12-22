package ccsa.server;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.store.Database;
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
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** With {@code ccsa.redaction.enabled=false} the raw text leaves the server and the UI is told. */
@SpringBootTest(
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = {"ccsa.redaction.enabled=false", "ccsa.show-thinking=true"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RedactionDisabledApiTest {

  static final String FAKE_KEY = "sk-ant-api03-FAKEFAKEFAKEFAKEFAKE0123456789";
  static final String SESSION = "sess-redaction-off";
  static final Path HOME = tempHome();

  @DynamicPropertySource
  static void home(DynamicPropertyRegistry registry) {
    registry.add("ccsa.home", () -> HOME.toString());
  }

  @Autowired TestRestTemplate rest;
  @Autowired Database db;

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
        ps.setString(2, "uuid-prompt-off");
        ps.setObject(3, OffsetDateTime.parse("2026-12-20T10:00:00Z"));
        ps.setString(4, "deploy with " + FAKE_KEY);
        ps.setInt(5, 40);
        ps.executeUpdate();
      }
    }
  }

  @Test
  void rawKeyIsReturnedAndHeaderSaysDisabled() {
    ResponseEntity<String> timeline =
        rest.getForEntity("/api/v1/sessions/" + SESSION + "/timeline", String.class);
    assertThat(timeline.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(timeline.getBody()).contains(FAKE_KEY).contains("\"redacted\":false");

    ResponseEntity<String> csv =
        rest.getForEntity("/api/v1/sessions/" + SESSION + "/timeline/export", String.class);
    assertThat(csv.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(csv.getHeaders().getFirst("X-Ccsa-Redaction")).isEqualTo("disabled");
    assertThat(csv.getBody()).contains(FAKE_KEY);
  }

  @Test
  void settingsShowRedactionOffAndThinkingOptIn() {
    ResponseEntity<String> r = rest.getForEntity("/api/v1/settings", String.class);

    assertThat(r.getBody())
        .contains("\"enabled\":false")
        .contains("\"rules\":[]")
        .contains("\"showThinking\":true");
  }

  static Path tempHome() {
    try {
      return Files.createTempDirectory("ccsa-redaction-off-test");
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
