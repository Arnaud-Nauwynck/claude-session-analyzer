package ccsa.cli;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.store.Database;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IndexCommandTest {

  private static final String LINE =
      "{\"type\":\"user\",\"uuid\":\"u1\",\"sessionId\":\"cli1\",\"cwd\":\"/work/demo\","
          + "\"timestamp\":\"2026-01-01T10:00:00Z\",\"version\":\"2.0.1\","
          + "\"message\":{\"role\":\"user\",\"content\":\"hi\"}}\n";

  @TempDir Path dir;

  private PrintStream oldOut;
  private PrintStream oldErr;
  private final ByteArrayOutputStream out = new ByteArrayOutputStream();
  private final ByteArrayOutputStream err = new ByteArrayOutputStream();

  @BeforeEach
  void capture() {
    oldOut = System.out;
    oldErr = System.err;
    System.setOut(new PrintStream(out, true));
    System.setErr(new PrintStream(err, true));
  }

  @AfterEach
  void restore() {
    System.setOut(oldOut);
    System.setErr(oldErr);
  }

  @Test
  void indexThenSessionsListsTheSession() throws Exception {
    Path cfg = dir.resolve("claude");
    Path project = cfg.resolve("projects").resolve("-work-demo");
    Files.createDirectories(project);
    Files.writeString(project.resolve("cli1.jsonl"), LINE);
    Path home = dir.resolve("home");

    assertThat(Main.run("index", "--config-dir", cfg.toString(), "--home", home.toString()))
        .isZero();
    assertThat(out.toString())
        .contains("1 indexed")
        .contains("indexed cli1")
        .contains("ccsa index: compacted");

    out.reset();
    assertThat(Main.run("sessions", "--home", home.toString())).isZero();
    assertThat(out.toString()).contains("cli1").contains("-work-demo").contains("1 session(s)");

    out.reset();
    assertThat(Main.run("sessions", "--project", "-nope", "--home", home.toString())).isZero();
    assertThat(out.toString()).contains("0 session(s)");
  }

  @Test
  void relativeConfigDirIsResolvedAgainstTheWorkingDirectory() throws Exception {
    Path cfg = dir.resolve("claude");
    Path project = cfg.resolve("projects").resolve("-work-demo");
    Files.createDirectories(project);
    Files.writeString(project.resolve("cli1.jsonl"), LINE);
    Path relative = Path.of("").toAbsolutePath().relativize(cfg);
    Path home = dir.resolve("home");

    assertThat(Main.run("index", "--config-dir", relative.toString(), "--home", home.toString()))
        .isZero();
    assertThat(out.toString()).contains("1 indexed").contains("indexed cli1");
  }

  @Test
  void patternFileIsAppliedToTheIndexedCalls() throws Exception {
    Path cfg = dir.resolve("claude");
    Path project = cfg.resolve("projects").resolve("-work-demo");
    Files.createDirectories(project);
    String call =
        "{\"type\":\"assistant\",\"uuid\":\"a1\",\"sessionId\":\"cli1\",\"cwd\":\"/work/demo\","
            + "\"timestamp\":\"2026-01-01T10:00:01Z\",\"message\":{\"role\":\"assistant\","
            + "\"content\":[{\"type\":\"tool_use\",\"id\":\"t1\",\"name\":\"Bash\","
            + "\"input\":{\"command\":\"git status\"}}]}}\n";
    Files.writeString(project.resolve("cli1.jsonl"), LINE + call);
    Path file = dir.resolve("patterns.yaml");
    Files.writeString(
        file,
        "version: 1\npatterns:\n  - name: my-git\n    group: build\n    syntax: RULE\n"
            + "    expression: \"Bash(git*)\"\n    priority: 1000\n");
    Path home = dir.resolve("home");

    assertThat(
            Main.run(
                "index",
                "--config-dir",
                cfg.toString(),
                "--home",
                home.toString(),
                "--patterns",
                file.toString()))
        .isZero();

    try (Database db = Database.open(home);
        Connection c = db.dataSource().getConnection();
        Statement s = c.createStatement();
        ResultSet rs =
            s.executeQuery(
                "SELECT COUNT(*) FROM tool_call_match m JOIN pattern p ON p.id = m.pattern_id"
                    + " WHERE p.name = 'my-git'")) {
      assertThat(rs.next()).isTrue();
      assertThat(rs.getInt(1)).isEqualTo(1);
    }
  }

  @Test
  void invalidPatternFileStopsTheIndexBeforeTheDatabaseIsOpened() throws Exception {
    Path file = dir.resolve("patterns.yaml");
    Files.writeString(file, "version: 1\nbogus: 1\n");
    Path home = dir.resolve("home");

    assertThat(Main.run("index", "--home", home.toString(), "--patterns", file.toString()))
        .isEqualTo(2);
    assertThat(err.toString()).contains("unknown key bogus");
    assertThat(home).doesNotExist();
  }

  @Test
  void pollWithoutWatchIsAUsageError() {
    assertThat(Main.run("index", "--poll", "--home", dir.toString())).isEqualTo(2);
    assertThat(err.toString()).contains("--poll needs --watch");
  }

  @Test
  void badSinceIsAUsageError() {
    assertThat(Main.run("sessions", "--since", "yesterday", "--home", dir.toString())).isEqualTo(2);
    assertThat(err.toString()).contains("--since");
  }

  @Test
  void sinceAcceptsRelativeAndDates() {
    Instant now = Instant.parse("2026-12-22T12:00:00Z");
    assertThat(SessionsCommand.parseSince("7d", now)).isEqualTo(now.minus(7, ChronoUnit.DAYS));
    assertThat(SessionsCommand.parseSince("12h", now)).isEqualTo(now.minus(12, ChronoUnit.HOURS));
    assertThat(SessionsCommand.parseSince("2026-12-01", now))
        .isEqualTo(Instant.parse("2026-12-01T00:00:00Z"));
  }
}
