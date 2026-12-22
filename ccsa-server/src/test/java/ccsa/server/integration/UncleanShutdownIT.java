package ccsa.server.integration;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.context.ExtractContext;
import ccsa.core.context.FileSystemRepoRootResolver;
import ccsa.core.extract.ExtractorRegistry;
import ccsa.store.Database;
import ccsa.store.Indexer;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * A separate indexing JVM is killed in the middle of an ingest ({@code destroyForcibly}). The next
 * open of the H2 file must succeed, and the next ingest must converge to the same state as an
 * ingest of the same corpus into a fresh home (idempotency).
 */
@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class UncleanShutdownIT {

  static final int SESSIONS = 40;
  static final String SESSION_ID_PREFIX = "sess-it-";

  /** Each session pauses this long in the child, so the 40 sessions take about 6 s to ingest. */
  static final long SESSION_PAUSE_MILLIS = 150L;

  /** The child is killed at a random time in [0, this) after its first session starts. */
  static final int KILL_WINDOW_MILLIS = 4000;

  static final List<String> TABLES =
      List.of("project", "session", "session_file", "prompt", "assistant_turn", "tool_call");

  static final Path CONFIG = tempDir("ccsa-it-crash-config");
  static final Path CRASH_HOME = tempDir("ccsa-it-crash-home");
  static final Path CLEAN_HOME = tempDir("ccsa-it-clean-home");

  @BeforeAll
  void writeCorpus() throws IOException {
    IntegrationCorpus.writeSessions(CONFIG, SESSIONS);
  }

  @Test
  void killedIngestLeavesDatabaseOpenableAndNextIngestConverges() throws Exception {
    // 1. Kill an indexing JVM at a random time after it has started ingesting.
    long seed = System.nanoTime();
    Random random = new Random(seed);
    long killAfterMillis = random.nextInt(KILL_WINDOW_MILLIS);
    Path log = Files.createTempFile("ccsa-it-crash", ".log");
    Process child = ChildJvm.startIndexer(CRASH_HOME, CONFIG, SESSION_PAUSE_MILLIS, log);
    waitForLine(log, "extracting " + SESSION_ID_PREFIX, Duration.ofSeconds(60));
    Thread.sleep(killAfterMillis);
    child.destroyForcibly();
    assertThat(child.waitFor(30, TimeUnit.SECONDS)).as("child killed").isTrue();
    assertThat(ChildJvm.readAll(log)).as("child output").doesNotContain("DONE");

    // 2. The killed ingest left the database consistent: a session is written with its files and
    // its child rows, or not at all.
    try (Database db = Database.open(CRASH_HOME)) {
      Set<String> sessions = sessionIdsOf(db, "session");
      assertThat(sessionIdsOf(db, "session_file"))
          .as("session_file ids after kill (seed %d, killed after %d ms)", seed, killAfterMillis)
          .isEqualTo(sessions);
      for (String table : List.of("prompt", "assistant_turn", "tool_call")) {
        assertThat(sessionIdsOf(db, table))
            .as("%s ids after kill (seed %d, killed after %d ms)", table, seed, killAfterMillis)
            .isEqualTo(sessions);
      }
    }

    // 3. The database opens again and the ingest completes.
    Snapshot afterCrash;
    try (Database db = Database.open(CRASH_HOME)) {
      new Indexer(db, ExtractorRegistry.load(), context(CONFIG), 2)
          .index(CONFIG, false, line -> {});
      afterCrash = Snapshot.of(db);
    }

    // 4. A clean ingest of the same corpus into a fresh home.
    Snapshot clean;
    try (Database db = Database.open(CLEAN_HOME)) {
      new Indexer(db, ExtractorRegistry.load(), context(CONFIG), 2)
          .index(CONFIG, false, line -> {});
      clean = Snapshot.of(db);
    }

    assertThat(clean.sessionIds()).hasSize(SESSIONS);
    assertThat(afterCrash).isEqualTo(clean);

    // 5. Another ingest changes nothing (idempotent).
    try (Database db = Database.open(CRASH_HOME)) {
      new Indexer(db, ExtractorRegistry.load(), context(CONFIG), 2)
          .index(CONFIG, false, line -> {});
      assertThat(Snapshot.of(db)).isEqualTo(clean);
    }
  }

  /** The ids of the sessions that have at least one row in {@code table}. */
  private static Set<String> sessionIdsOf(Database db, String table) throws SQLException {
    Set<String> ids = new TreeSet<>();
    try (Connection c = db.dataSource().getConnection();
        Statement st = c.createStatement();
        ResultSet rs = st.executeQuery("SELECT DISTINCT session_id FROM " + table)) {
      while (rs.next()) {
        ids.add(rs.getString(1));
      }
    }
    return ids;
  }

  private static void waitForLine(Path log, String prefix, Duration timeout)
      throws InterruptedException, IOException {
    long deadline = System.nanoTime() + timeout.toNanos();
    while (System.nanoTime() < deadline) {
      if (Files.exists(log)) {
        boolean found =
            Files.readAllLines(log, StandardCharsets.UTF_8).stream()
                .anyMatch(l -> l.startsWith(prefix));
        if (found) {
          return;
        }
      }
      Thread.sleep(20L);
    }
    throw new IllegalStateException("child did not print '" + prefix + "' within " + timeout);
  }

  private static ExtractContext context(Path cfg) {
    return ExtractContext.of(
        System.getProperty("user.home"),
        cfg.toString(),
        new FileSystemRepoRootResolver(),
        Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
  }

  private static Path tempDir(String prefix) {
    try {
      return Files.createTempDirectory(prefix);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Row counts per table plus the sorted session ids: what "the same state" means here. */
  record Snapshot(List<Long> counts, List<String> sessionIds) {

    static Snapshot of(Database db) throws SQLException {
      List<Long> counts = new ArrayList<>();
      try (Connection c = db.dataSource().getConnection();
          Statement st = c.createStatement()) {
        for (String table : TABLES) {
          try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rs.next();
            counts.add(rs.getLong(1));
          }
        }
        List<String> ids = new ArrayList<>();
        try (ResultSet rs = st.executeQuery("SELECT session_id FROM session ORDER BY session_id")) {
          while (rs.next()) {
            ids.add(rs.getString(1));
          }
        }
        return new Snapshot(counts, ids);
      }
    }
  }
}
