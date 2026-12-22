package ccsa.server.integration;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.context.ExtractContext;
import ccsa.core.context.FileSystemRepoRootResolver;
import ccsa.core.extract.ExtractorRegistry;
import ccsa.store.Database;
import ccsa.store.Indexer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The server and a separate CLI-style JVM open the same temporary H2 file at the same time (through
 * {@code AUTO_SERVER}). The server stays up and answers reads while the CLI indexes; afterwards
 * both see the same data. A re-index after one changed session finishes within the PRD's 2 s
 * target.
 */
@Tag("integration")
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CliServerConcurrencyIT {

  static final int SESSIONS = 30;
  static final Path HOME = tempDir("ccsa-it-concurrency-home");
  static final Path CONFIG = tempDir("ccsa-it-concurrency-config");

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry registry) {
    registry.add("ccsa.home", () -> HOME.toString());
  }

  @Autowired TestRestTemplate rest;
  @Autowired Database db;

  @BeforeAll
  void writeCorpus() throws IOException {
    IntegrationCorpus.writeSessions(CONFIG, SESSIONS);
  }

  @Test
  void serverAnswersWhileCliIndexesThenBothSeeSameData() throws Exception {
    Path log = Files.createTempFile("ccsa-it-cli", ".log");
    Process cli = ChildJvm.startIndexer(HOME, CONFIG, 30L, log);

    int reads = 0;
    while (cli.isAlive()) {
      ResponseEntity<String> r = postSessionsQuery();
      assertThat(r.getStatusCode()).as("grid read body: %s", r.getBody()).isEqualTo(HttpStatus.OK);
      reads++;
      Thread.sleep(20L);
    }
    assertThat(cli.waitFor()).as("CLI exit code").isZero();
    assertThat(reads).as("server reads during CLI index").isPositive();

    List<String> out = ChildJvm.readAll(log);
    assertThat(out).contains("DONE");

    // The server's own connection sees everything the CLI wrote.
    assertThat(count("session")).isEqualTo(SESSIONS);
    assertThat(count("session_file")).isEqualTo(SESSIONS);
    assertThat(count("prompt")).isEqualTo(SESSIONS);

    // And the REST API answers with the same sessions.
    ResponseEntity<String> after = postSessionsQuery();
    assertThat(after.getStatusCode()).isEqualTo(HttpStatus.OK);
    String grid = after.getBody();
    for (int i = 0; i < SESSIONS; i++) {
      assertThat(grid).contains(IntegrationCorpus.sessionId(i));
    }
  }

  @Test
  void reindexAfterOneChangedSessionIsIncrementalAndUnderTwoSeconds() throws Exception {
    int index = 7;
    String sid = IntegrationCorpus.sessionId(index);
    Path file = IntegrationCorpus.sessionFile(CONFIG, index);
    long promptsBefore = promptCount(sid);

    IntegrationCorpus.appendTurn(CONFIG, index, 1);

    Indexer indexer = new Indexer(db, ExtractorRegistry.load(), context(), 2);
    long started = System.nanoTime();
    indexer.index(CONFIG, false, line -> {});
    long elapsedMillis = (System.nanoTime() - started) / 1_000_000L;

    assertThat(elapsedMillis).as("incremental re-index time (ms)").isLessThanOrEqualTo(2_000L);
    assertThat(promptCount(sid)).isEqualTo(promptsBefore + 1);
    assertThat(storedSize(file)).isEqualTo(Files.size(file));
    assertThat(count("session")).isEqualTo(SESSIONS);
  }

  private ResponseEntity<String> postSessionsQuery() {
    HttpHeaders headers = new HttpHeaders();
    headers.setContentType(MediaType.APPLICATION_JSON);
    return rest.exchange(
        "/api/v1/sessions/query",
        HttpMethod.POST,
        new HttpEntity<>("{\"startRow\":0,\"endRow\":1000}", headers),
        String.class);
  }

  private static ExtractContext context() {
    return ExtractContext.of(
        System.getProperty("user.home"),
        CONFIG.toString(),
        new FileSystemRepoRootResolver(),
        Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
  }

  private long count(String table) throws SQLException {
    return scalar("SELECT COUNT(*) FROM " + table, List.of());
  }

  private long promptCount(String sessionId) throws SQLException {
    return scalar("SELECT COUNT(*) FROM prompt WHERE session_id = ?", List.of(sessionId));
  }

  private long storedSize(Path file) throws SQLException {
    return scalar("SELECT size FROM session_file WHERE path = ?", List.of(file.toString()));
  }

  private long scalar(String sql, List<Object> args) throws SQLException {
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < args.size(); i++) {
        ps.setObject(i + 1, args.get(i));
      }
      try (ResultSet rs = ps.executeQuery()) {
        assertThat(rs.next()).isTrue();
        return rs.getLong(1);
      }
    }
  }

  private static Path tempDir(String prefix) {
    try {
      return Files.createTempDirectory(prefix);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
