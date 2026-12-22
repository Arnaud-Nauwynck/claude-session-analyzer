package ccsa.store;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.context.ExtractContext;
import ccsa.core.context.FileSystemRepoRootResolver;
import ccsa.core.extract.ExtractorRegistry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ArchiveTest {

  private static final String USER_LINE =
      "{\"type\":\"user\",\"uuid\":\"u1\",\"sessionId\":\"s1\",\"cwd\":\"/work/demo\","
          + "\"timestamp\":\"2026-01-01T10:00:00Z\",\"version\":\"2.0.1\","
          + "\"message\":{\"role\":\"user\",\"content\":\"list files\"}}\n";

  private static final String TOOL_RESULT_LINE =
      "{\"type\":\"user\",\"uuid\":\"u2\",\"parentUuid\":\"u1\",\"sessionId\":\"s1\","
          + "\"timestamp\":\"2026-01-01T10:00:02Z\",\"version\":\"2.0.1\","
          + "\"message\":{\"role\":\"user\",\"content\":[{\"type\":\"tool_result\","
          + "\"tool_use_id\":\"t1\",\"content\":\"out.txt and a long body\"}]}}\n";

  private static final String SUBAGENT_LINE =
      "{\"type\":\"user\",\"uuid\":\"sa1\",\"sessionId\":\"s1\",\"isSidechain\":true,"
          + "\"agentId\":\"abc\",\"timestamp\":\"2026-01-01T10:00:01Z\",\"version\":\"2.0.1\","
          + "\"message\":{\"role\":\"user\",\"content\":\"sub task\"}}\n";

  @TempDir Path dir;

  private Path configDir;
  private Path s1;
  private Path subagent;

  private static ExtractContext context() {
    return ExtractContext.of(
        "/home/nobody",
        "/home/nobody/.claude",
        new FileSystemRepoRootResolver(),
        Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
  }

  private void writeCorpus() throws Exception {
    configDir = dir.resolve("claude");
    Path project = configDir.resolve("projects").resolve("-work-demo");
    Files.createDirectories(project.resolve("s1").resolve("subagents"));
    s1 = project.resolve("s1.jsonl");
    Files.writeString(s1, USER_LINE + TOOL_RESULT_LINE);
    subagent = project.resolve("s1").resolve("subagents").resolve("agent-abc.jsonl");
    Files.writeString(subagent, SUBAGENT_LINE);
  }

  private Indexer.Report run(Database db, Archive archive) throws Exception {
    List<String> log = new ArrayList<>();
    return new Indexer(db, ExtractorRegistry.load(), context(), 2, archive)
        .index(configDir, false, log::add);
  }

  private static String archivedPath(Database db, Path file) throws SQLException {
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps =
            c.prepareStatement("SELECT archived_path FROM session_file WHERE path = ?")) {
      ps.setString(1, file.toString());
      try (ResultSet rs = ps.executeQuery()) {
        assertThat(rs.next()).isTrue();
        return rs.getString(1);
      }
    }
  }

  private static byte[] bytesOf(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  @Test
  void bodyIsReadFromTheArchiveAfterTheOriginalIsDeleted() throws Exception {
    writeCorpus();
    Archive archive = new Archive(dir.resolve("archive"));
    try (Database db = Database.open(dir.resolve("home"))) {
      run(db, archive);

      Path mainArchive = archive.pathFor("s1", null);
      assertThat(mainArchive).exists();
      assertThat(archivedPath(db, s1)).isEqualTo(mainArchive.toString());
      assertThat(archivedPath(db, subagent)).isEqualTo(archive.pathFor("s1", "abc").toString());
      assertThat(archive.pathFor("s1", "abc"))
          .isEqualTo(
              dir.resolve("archive")
                  .resolve("s1")
                  .resolve("subagents")
                  .resolve("abc.jsonl.zst")
                  .toAbsolutePath()
                  .normalize());

      // The tool_result body: its byte offset is the length of the line before it.
      long offset = bytesOf(USER_LINE).length;
      int length = bytesOf(TOOL_RESULT_LINE).length;
      byte[] expected = bytesOf(TOOL_RESULT_LINE);

      assertThat(BodyReader.readIndexed(db, s1, offset, length)).isEqualTo(expected);

      Files.delete(s1);
      assertThat(BodyReader.readIndexed(db, s1, offset, length)).isEqualTo(expected);
      // The subagent file is archived as well and still readable.
      assertThat(BodyReader.readIndexed(db, subagent, 0, bytesOf(SUBAGENT_LINE).length))
          .isEqualTo(bytesOf(SUBAGENT_LINE));
    }
  }

  @Test
  void aChangedSourceFallsBackToTheArchive() throws Exception {
    writeCorpus();
    Archive archive = new Archive(dir.resolve("archive"));
    try (Database db = Database.open(dir.resolve("home"))) {
      run(db, archive);
      long offset = bytesOf(USER_LINE).length;
      int length = bytesOf(TOOL_RESULT_LINE).length;
      byte[] expected = bytesOf(TOOL_RESULT_LINE);

      // Same length, different first bytes: the head hash no longer matches the live file.
      String rewritten = USER_LINE.replace("\"u1\"", "\"u9\"") + TOOL_RESULT_LINE;
      Files.writeString(s1, rewritten);

      assertThat(BodyReader.readIndexed(db, s1, offset, length)).isEqualTo(expected);
    }
  }

  @Test
  void noArchiveMeansNoArchivedPathAndNoArchiveFiles() throws Exception {
    writeCorpus();
    Path archiveDir = dir.resolve("archive");
    try (Database db = Database.open(dir.resolve("home"))) {
      run(db, null);
      assertThat(archiveDir).doesNotExist();
      assertThat(archivedPath(db, s1)).isNull();
    }
  }

  @Test
  void archiveRoundTripsTheExactBytes() throws Exception {
    writeCorpus();
    Archive archive = new Archive(dir.resolve("archive"));
    Path copy = archive.store(s1, "s1", null);
    try (var in = Archive.open(copy)) {
      assertThat(in.readAllBytes()).isEqualTo(Files.readAllBytes(s1));
    }
  }
}
