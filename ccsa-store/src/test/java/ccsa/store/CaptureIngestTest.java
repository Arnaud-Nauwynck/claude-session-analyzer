package ccsa.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import ccsa.core.capture.CaptureReader;
import ccsa.core.context.ExtractContext;
import ccsa.core.context.FileSystemRepoRootResolver;
import ccsa.core.extract.ExtractorRegistry;
import ccsa.core.extract.FileRule;
import ccsa.core.extract.FileRules;
import ccsa.core.extract.ModifiedFileRow;
import ccsa.core.extract.ModifiedFilesExtractor;
import ccsa.core.parse.SessionFileParser;
import ccsa.core.pattern.PatternFiles;
import ccsa.core.session.Session;
import ccsa.core.session.SessionAssembler;
import ccsa.core.session.SourceFile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Ingest of the ccsa-hook capture logs, the fourth source (E15). */
class CaptureIngestTest {

  /** A {@code sed -i} that succeeds, then a formatter that fails after writing. */
  private static final String SESSION =
      """
      {"type":"user","uuid":"u1","sessionId":"s1","cwd":"/work/demo","timestamp":"2026-01-01T10:00:00Z","version":"2.0.1","message":{"role":"user","content":"rename"}}
      {"type":"assistant","uuid":"a1","parentUuid":"u1","sessionId":"s1","timestamp":"2026-01-01T10:00:01Z","version":"2.0.1","message":{"role":"assistant","id":"m1","model":"claude-test","content":[{"type":"tool_use","id":"t1","name":"Bash","input":{"command":"sed -i s/a/b/ src/A.java"}}],"usage":{"input_tokens":1,"output_tokens":1}}}
      {"type":"user","uuid":"u2","parentUuid":"a1","sessionId":"s1","timestamp":"2026-01-01T10:00:02Z","version":"2.0.1","message":{"role":"user","content":[{"type":"tool_result","tool_use_id":"t1","content":""}]}}
      {"type":"assistant","uuid":"a2","parentUuid":"u2","sessionId":"s1","timestamp":"2026-01-01T10:05:00Z","version":"2.0.1","message":{"role":"assistant","id":"m2","model":"claude-test","content":[{"type":"tool_use","id":"t2","name":"Bash","input":{"command":"make fmt"}}],"usage":{"input_tokens":1,"output_tokens":1}}}
      {"type":"user","uuid":"u3","parentUuid":"a2","sessionId":"s1","timestamp":"2026-01-01T10:05:09Z","version":"2.0.1","message":{"role":"user","content":[{"type":"tool_result","tool_use_id":"t2","content":"boom","is_error":true}]}}
      """;

  /** The second call has no toolUseId; the last line is still being written. */
  private static final String CAPTURE =
      """
      {"kind":"change","sessionId":"s1","toolUseId":"t1","cmd":"sed -i s/a/b/ src/A.java","path":"/work/demo/src/A.java","relPath":"src/A.java","op":"modified","ts":"2026-01-01T10:00:02Z"}
      {"kind":"timing","sessionId":"s1","toolUseId":"t1","preMs":3,"postMs":4,"changes":1,"ts":"2026-01-01T10:00:02Z"}
      {"kind":"change","sessionId":"s1","cmd":"make fmt","path":"/work/demo/gen/B.java","relPath":"gen/B.java","op":"created","ts":"2026-01-01T10:05:10Z"}
      {"kind":"session-change","sessionId":"s1","path":"/work/demo/bg.log","relPath":"bg.log","op":"created","ts":"2026-01-01T10:09:00Z"}
      {"kind":"change","sessionId":"s1","toolUseId":"t1","path":"/work/demo/half""";

  private static final String EVENTS =
      "SELECT repo_rel_path, tool_use_id, kind, source, confidence FROM file_event"
          + " ORDER BY repo_rel_path, source";

  @TempDir Path dir;

  private static ExtractContext context() {
    return ExtractContext.of(
        "/home/nobody",
        "/home/nobody/.claude",
        new FileSystemRepoRootResolver(),
        Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
  }

  private Path writeSession() throws IOException {
    Path project = dir.resolve("claude/projects/-work-demo");
    Files.createDirectories(project);
    return Files.writeString(project.resolve("s1.jsonl"), SESSION);
  }

  private Path writeCapture(Path home) throws IOException {
    Path capture = Files.createDirectories(home.resolve("capture"));
    return Files.writeString(capture.resolve("s1.jsonl"), CAPTURE);
  }

  private Indexer.Report index(Database db) throws IOException {
    return new Indexer(db, ExtractorRegistry.load(), context(), 2)
        .index(dir.resolve("claude"), false, line -> {});
  }

  @Test
  void e04ShowsHookSourcedWritesForASedCall() throws IOException {
    Path file = writeSession();
    Path home = dir.resolve("home");
    writeCapture(home);
    List<ccsa.core.model.Entry> entries = new ArrayList<>();
    SessionFileParser.parse(file, entries::add);
    Session session = SessionAssembler.assemble("s1", List.of(new SourceFile(file, entries)));

    List<ModifiedFileRow> rows =
        new ModifiedFilesExtractor()
            .extract(
                session, context().withCaptures(CaptureReader.directory(home.resolve("capture"))))
            .toList();

    assertThat(rows)
        .extracting(
            ModifiedFileRow::repoRelPath,
            ModifiedFileRow::op,
            ModifiedFileRow::editCount,
            ModifiedFileRow::exactEvents,
            ModifiedFileRow::heuristicEvents)
        .containsExactly(
            // Once: the hook event replaces the heuristic one of the same write.
            tuple("src/A.java", ModifiedFileRow.Op.UPDATE, 1L, 1L, 0L),
            tuple("gen/B.java", ModifiedFileRow.Op.CREATE, 1L, 1L, 0L));
  }

  @Test
  void mergesTheCaptureIntoFileEventsAndTheDirectoryRollup() throws Exception {
    writeSession();
    Path home = dir.resolve("home");
    try (Database db = Database.open(home)) {
      assertThat(index(db).sessionsIndexed()).isEqualTo(1);
      assertThat(query(db, EVENTS))
          .containsExactly("src/A.java|t1|WRITTEN|BASH_HEURISTIC|HEURISTIC");

      // A capture log alone makes the session dirty.
      Path log = writeCapture(home);
      assertThat(index(db).sessionsIndexed()).isEqualTo(1);
      assertThat(index(db).sessionsUnchanged()).isEqualTo(1);

      assertThat(query(db, EVENTS))
          .containsExactly("gen/B.java|t2|WRITTEN|HOOK|EXACT", "src/A.java|t1|WRITTEN|HOOK|EXACT");
      assertThat(
              query(
                  db,
                  "SELECT scope, repo_rel_path, tool_use_id, entry_uuid, command, op"
                      + " FROM bash_side_effect ORDER BY ts"))
          .containsExactly(
              "CALL|src/A.java|t1|a1|sed -i s/a/b/ src/A.java|MODIFIED",
              "CALL|gen/B.java|t2|a2|make fmt|CREATED",
              "SESSION|bg.log|null|null|null|CREATED");
      assertThat(query(db, "SELECT last_offset < size FROM capture_file")).containsExactly("TRUE");
      assertThat(
              query(
                  db,
                  "SELECT p.rel_path, d.events FROM dir_stat d JOIN path p ON p.id = d.path_id"
                      + " WHERE p.rel_path IN ('.', 'gen') ORDER BY p.rel_path"))
          .containsExactly(".|2", "gen|1");

      // A file rule re-match of the calls keeps the hook events and does not bring back the
      // heuristic event they replaced.
      List<FileRule> rules =
          FileRules.parse(
              PatternFiles.read(
                      "version: 1\nfileRules:\n"
                          + "- pattern: \"Bash(sed:*)\"\n  kind: written\n  from: command-args\n")
                  .fileRules());
      FileRuleRematch.rematch(db, context().withFileRules(rules), rules, done -> {});
      assertThat(query(db, EVENTS + ", kind"))
          .filteredOn(row -> row.startsWith("src/A.java"))
          .containsExactly("src/A.java|t1|WRITTEN|HOOK|EXACT");

      // Gone again: so are its rows.
      Files.writeString(log, "", StandardOpenOption.TRUNCATE_EXISTING);
      Files.delete(log);
      assertThat(index(db).sessionsIndexed()).isEqualTo(1);
      assertThat(query(db, "SELECT COUNT(*) FROM bash_side_effect")).containsExactly("0");
      assertThat(query(db, "SELECT COUNT(*) FROM capture_file")).containsExactly("0");
    }
  }

  private static List<String> query(Database db, String sql) throws SQLException {
    try (Connection c = db.dataSource().getConnection();
        Statement st = c.createStatement();
        ResultSet rs = st.executeQuery(sql)) {
      int columns = rs.getMetaData().getColumnCount();
      List<String> out = new ArrayList<>();
      while (rs.next()) {
        List<String> row = new ArrayList<>();
        for (int i = 1; i <= columns; i++) {
          row.add(String.valueOf(rs.getString(i)));
        }
        out.add(String.join("|", row));
      }
      return out;
    }
  }
}
