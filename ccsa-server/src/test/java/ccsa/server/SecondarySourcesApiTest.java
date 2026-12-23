package ccsa.server;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.context.ExtractContext;
import ccsa.core.extract.ExtractorRegistry;
import ccsa.store.Database;
import ccsa.store.Indexer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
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

/** Memory, file history and prompt history, over a fixture Claude config directory. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SecondarySourcesApiTest {

  static final Path HOME = tempDir("ccsa-secondary-home");
  static final Path CONFIG = tempDir("ccsa-secondary-config");
  static final Path WORK = tempDir("ccsa-secondary-work");
  private static final String PROJECT = "-work-secondary";
  private static final String SESSION = "66666666-0000-4000-8000-000000000001";
  private static final String SECRET = "AKIAIOSFODNN7EXAMPLE";
  private static final ObjectMapper JSON = new ObjectMapper();

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry registry) {
    registry.add("ccsa.home", () -> HOME.toString());
    registry.add("ccsa.config-dir", () -> CONFIG.toString());
  }

  @Autowired TestRestTemplate rest;
  @Autowired Database db;

  private long pathId;

  @BeforeAll
  void index() throws Exception {
    Path project = Files.createDirectories(CONFIG.resolve("projects").resolve(PROJECT));
    Path file = WORK.resolve("a.txt");
    Files.writeString(file, "new line\n");
    Map<String, Object> edit =
        Map.of(
            "type",
            "tool_use",
            "id",
            "t1",
            "name",
            "Edit",
            "input",
            Map.of("file_path", file.toString(), "old_string", "old", "new_string", "new"));
    Map<String, Object> backup =
        Map.of("backupFileName", "abc123@v1", "version", 1, "backupTime", "2026-12-01T10:00:02Z");
    String jsonl =
        line(
                Map.of(
                    "type",
                    "user",
                    "uuid",
                    "u1",
                    "sessionId",
                    SESSION,
                    "cwd",
                    WORK.toString(),
                    "timestamp",
                    "2026-12-01T10:00:00Z",
                    "message",
                    Map.of("role", "user", "content", "change the file")))
            + line(
                Map.of(
                    "type", "assistant",
                    "uuid", "a1",
                    "parentUuid", "u1",
                    "sessionId", SESSION,
                    "cwd", WORK.toString(),
                    "timestamp", "2026-12-01T10:00:01Z",
                    "message", Map.of("id", "m1", "role", "assistant", "content", List.of(edit))))
            + line(
                Map.of(
                    "type", "user",
                    "uuid", "u2",
                    "parentUuid", "a1",
                    "sessionId", SESSION,
                    "cwd", WORK.toString(),
                    "timestamp", "2026-12-01T10:00:03Z",
                    "message",
                        Map.of(
                            "role",
                            "user",
                            "content",
                            List.of(
                                Map.of(
                                    "type", "tool_result",
                                    "tool_use_id", "t1",
                                    "content", "ok")))))
            + line(
                Map.of(
                    "type",
                    "file-history-snapshot",
                    "messageId",
                    "u1",
                    "snapshot",
                    Map.of("trackedFileBackups", Map.of("a.txt", backup))))
            // The shape of a real file-history-delta entry.
            + line(
                Map.of(
                    "type",
                    "file-history-delta",
                    "messageId",
                    "a1",
                    "snapshotMessageId",
                    "u1",
                    "trackingPath",
                    "a.txt",
                    "backup",
                    Map.of(
                        "backupFileName",
                        "abc123@v2",
                        "version",
                        2,
                        "backupTime",
                        "2026-12-01T10:00:04.010Z",
                        "realParentDir",
                        WORK.toString()),
                    "timestamp",
                    "2026-12-01T10:00:04.011Z"));
    Files.writeString(project.resolve(SESSION + ".jsonl"), jsonl);

    Path backups = Files.createDirectories(CONFIG.resolve("file-history").resolve(SESSION));
    Files.writeString(backups.resolve("abc123@v1"), "old line " + SECRET + "\n");
    Files.writeString(backups.resolve("abc123@v2"), "newer line\n");

    Path memory = Files.createDirectories(project.resolve("memory"));
    Files.writeString(memory.resolve("about.md"), "# About\n");
    Files.writeString(memory.resolve("MEMORY.md"), "- [About](about.md) key " + SECRET + "\n");

    Files.writeString(
        CONFIG.resolve("history.jsonl"),
        line(Map.of("display", "first prompt", "timestamp", 1000, "project", "/work/a"))
            + "not json\n"
            + line(Map.of("display", "use " + SECRET, "timestamp", 2000, "project", "/work/b")));

    ExtractContext ctx =
        ExtractContext.of(
            "/home/u",
            CONFIG.toString(),
            cwd -> WORK.toString(),
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
    Indexer.Report report =
        new Indexer(db, ExtractorRegistry.load(), ctx).index(CONFIG, false, l -> {});
    assertThat(report.errors()).isEmpty();
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement s =
            c.prepareStatement("SELECT path_id FROM file_event WHERE abs_path = ?")) {
      s.setString(1, file.toString());
      try (ResultSet rs = s.executeQuery()) {
        assertThat(rs.next()).isTrue();
        pathId = rs.getLong(1);
      }
    }
  }

  @Test
  void memoryListsTheIndexThenTheTopicsWithSecretsMasked() throws IOException {
    JsonNode files = ok("/api/v1/projects/" + PROJECT + "/memory").path("files");

    assertThat(files.findValuesAsText("name")).containsExactly("MEMORY.md", "about.md");
    assertThat(files.toString()).contains("[About](about.md)").doesNotContain(SECRET);
  }

  @Test
  void aProjectWithoutMemoryIsNotFound() {
    assertThat(get("/api/v1/projects/-none/memory").getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
  }

  @Test
  void historyGivesTheBackupAndTheCurrentContent() throws IOException {
    JsonNode body = ok("/api/v1/files/" + pathId + "/history?session=" + SESSION);

    assertThat(body.path("versions")).hasSize(2);
    assertThat(body.path("versions").get(1).path("content").asText()).isEqualTo("newer line\n");
    JsonNode v = body.path("versions").get(0);
    assertThat(v.path("version").asInt()).isEqualTo(1);
    assertThat(v.path("existed").asBoolean()).isTrue();
    assertThat(v.path("content").asText()).startsWith("old line").doesNotContain(SECRET);
    assertThat(body.path("current").asText()).isEqualTo("new line\n");
  }

  @Test
  void historyOfAnotherSessionIsEmptyAndAnUnknownPathIsNotFound() throws IOException {
    JsonNode body = ok("/api/v1/files/" + pathId + "/history?session=nope");

    assertThat(body.path("versions")).isEmpty();
    assertThat(body.path("current").isNull()).isTrue();
    assertThat(get("/api/v1/files/999999/history?session=" + SESSION).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
  }

  @Test
  void promptsAreNewestFirstAndSearchedAfterMasking() throws IOException {
    JsonNode all = ok("/api/v1/history/prompts");
    assertThat(all).hasSize(2);
    assertThat(all.get(1).path("text").asText()).isEqualTo("first prompt");
    assertThat(all.toString()).doesNotContain(SECRET);

    assertThat(ok("/api/v1/history/prompts?q=FIRST")).hasSize(1);
    assertThat(ok("/api/v1/history/prompts?project=/work/b")).hasSize(1);
    assertThat(ok("/api/v1/history/prompts?q=" + SECRET)).isEmpty();
    assertThat(get("/api/v1/history/prompts?limit=0").getStatusCode())
        .isEqualTo(HttpStatus.BAD_REQUEST);
  }

  private ResponseEntity<String> get(String url) {
    return rest.getForEntity(url, String.class);
  }

  private JsonNode ok(String url) throws IOException {
    ResponseEntity<String> response = get(url);
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    return JSON.readTree(response.getBody());
  }

  private static String line(Map<String, Object> entry) throws IOException {
    return JSON.writeValueAsString(entry) + "\n";
  }

  private static Path tempDir(String prefix) {
    try {
      return Files.createTempDirectory(prefix);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
