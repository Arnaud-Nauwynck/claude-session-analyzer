package ccsa.store;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.context.ExtractContext;
import ccsa.core.extract.Extractor;
import ccsa.core.extract.ExtractorRegistry;
import ccsa.core.session.Session;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Indexing of deleted, duplicated and resumed session files. */
class IndexerRegressionTest {

  @TempDir Path dir;

  private Path config;
  private Database db;
  private Archive archive;
  private Indexer indexer;

  @BeforeEach
  void open() {
    config = dir.resolve("claude");
    db = Database.open(dir.resolve("home"));
    archive = new Archive(dir.resolve("home/archive"));
    ExtractContext ctx =
        ExtractContext.of(
            "/home/u",
            config.toString(),
            cwd -> cwd,
            Clock.fixed(java.time.Instant.EPOCH, ZoneOffset.UTC));
    indexer = new Indexer(db, ExtractorRegistry.load(), ctx, 2, archive);
  }

  @AfterEach
  void close() {
    db.close();
  }

  private static String user(String session, String uuid, String parent, int minute, String text) {
    return entry(session, uuid, parent, minute, "user")
        + ",\"message\":{\"role\":\"user\",\"content\":\""
        + text
        + "\"}}";
  }

  private static String call(String session, String uuid, String parent, int minute, String id) {
    return entry(session, uuid, parent, minute, "assistant")
        + ",\"message\":{\"id\":\"m"
        + id
        + "\",\"role\":\"assistant\",\"model\":\"claude-x\",\"usage\":{\"input_tokens\":10,"
        + "\"output_tokens\":5},\"content\":[{\"type\":\"tool_use\",\"id\":\""
        + id
        + "\",\"name\":\"Bash\",\"input\":{\"command\":\"ls\"}}]}}";
  }

  private static String result(String session, String uuid, String parent, int minute, String id) {
    return entry(session, uuid, parent, minute, "user")
        + ",\"message\":{\"role\":\"user\",\"content\":[{\"type\":\"tool_result\","
        + "\"tool_use_id\":\""
        + id
        + "\",\"content\":\"ok\"}]}}";
  }

  private static String entry(String session, String uuid, String parent, int minute, String type) {
    return "{\"sessionId\":\""
        + session
        + "\",\"uuid\":\""
        + uuid
        + "\",\"parentUuid\":"
        + (parent == null ? "null" : "\"" + parent + "\"")
        + ",\"cwd\":\"/w\",\"timestamp\":\"2026-01-01T10:"
        + String.format("%02d", minute)
        + ":00.000Z\",\"type\":\""
        + type
        + "\"";
  }

  private Path write(String project, String file, String... lines) throws IOException {
    Path path = config.resolve("projects").resolve(project).resolve(file);
    Files.createDirectories(path.getParent());
    Files.write(path, List.of(lines));
    return path;
  }

  private Indexer.Report index(boolean rebuild) throws IOException {
    Indexer.Report report = indexer.index(config, rebuild, line -> {});
    assertThat(report.errors()).isEmpty();
    return report;
  }

  private List<String> query(String sql) throws SQLException {
    List<String> out = new ArrayList<>();
    try (Connection c = db.dataSource().getConnection();
        Statement st = c.createStatement();
        ResultSet rs = st.executeQuery(sql)) {
      while (rs.next()) {
        out.add(rs.getString(1));
      }
    }
    return out;
  }

  @Test
  void deletedSubagentFileIsReadFromTheArchiveAndSettles() throws Exception {
    write("p", "s1.jsonl", user("s1", "u1", null, 1, "go"));
    Path sub = write("p", "s1/subagents/agent-abc.jsonl", call("s1", "a1", null, 2, "t1"));
    index(false);
    Files.delete(sub);

    index(false);
    assertThat(index(false).sessionsUnchanged()).isEqualTo(1);
    assertThat(query("SELECT tool_use_id FROM tool_call")).containsExactly("t1");
  }

  @Test
  void deletedSubagentFileWithoutArchiveSettles() throws Exception {
    Indexer plain =
        new Indexer(
            db,
            ExtractorRegistry.load(),
            ExtractContext.of("/home/u", config.toString(), cwd -> cwd, Clock.systemUTC()));
    write("p", "s1.jsonl", user("s1", "u1", null, 1, "go"));
    Path sub = write("p", "s1/subagents/agent-abc.jsonl", call("s1", "a1", null, 2, "t1"));
    plain.index(config, false, line -> {});
    Files.delete(sub);

    plain.index(config, false, line -> {});

    assertThat(plain.index(config, false, line -> {}).sessionsUnchanged()).isEqualTo(1);
  }

  /** The given extractor, failing with an Error on the session {@code bad}. */
  private static <R extends Record> Extractor<R> failingOnBad(Extractor<R> delegate) {
    return new Extractor<R>() {
      @Override
      public String id() {
        return delegate.id();
      }

      @Override
      public Class<R> rowType() {
        return delegate.rowType();
      }

      @Override
      public Stream<R> extract(Session session, ExtractContext ctx) {
        if (session.id().equals("bad")) {
          throw new StackOverflowError("too deep");
        }
        return delegate.extract(session, ctx);
      }
    };
  }

  @Test
  void anErrorInOneSessionIsReportedForThatSessionOnly() throws Exception {
    List<Extractor<?>> extractors = new ArrayList<>(ExtractorRegistry.load().all());
    extractors.set(0, failingOnBad(extractors.get(0)));
    Indexer failing =
        new Indexer(
            db,
            ExtractorRegistry.of(extractors),
            ExtractContext.of("/home/u", config.toString(), cwd -> cwd, Clock.systemUTC()));
    write("p", "bad.jsonl", user("bad", "u1", null, 1, "go"));
    write("p", "good.jsonl", user("good", "u2", null, 2, "go"));

    Indexer.Report report = failing.index(config, false, line -> {});

    assertThat(report.sessionsIndexed()).isEqualTo(1);
    assertThat(report.errors())
        .singleElement()
        .asString()
        .startsWith("bad: StackOverflowError: too deep");
    assertThat(query("SELECT session_id FROM session")).containsExactly("good");
  }

  @Test
  void overLongPathsAndCommandsAreCutNotRejected() throws Exception {
    String path = "/w/" + "d".repeat(10_000) + "/x.java";
    String command = "echo x > " + path;
    write(
        "p",
        "s1.jsonl",
        user("s1", "u1", null, 1, "go ".repeat(400)),
        tool("s1", "a1", "u1", 2, "t1", "Write", "{\"file_path\":\"" + path + "\"}"),
        tool("s1", "a2", "a1", 3, "t2", "Bash", "{\"command\":\"" + command + "\"}"),
        result("s1", "r1", "a2", 4, "t1"),
        result("s1", "r2", "r1", 5, "t2"));

    assertThat(index(false).sessionsIndexed()).isEqualTo(1);

    assertThat(query("SELECT COUNT(*) FROM tool_call")).containsExactly("2");
    assertThat(query("SELECT MAX(LENGTH(abs_path)) FROM file_event")).containsExactly("4096");
  }

  /**
   * Emoji are two UTF-16 units: whatever the limit of a column, one of the shifts splits a pair.
   */
  @Test
  void emojiAtEveryLimitAreStoredWhole() throws Exception {
    for (int shift = 0; shift < 2; shift++) {
      String s = "s" + shift;
      String text = "x".repeat(shift) + "\uD83D\uDE00".repeat(5_000);
      write(
          "p",
          s + ".jsonl",
          user(s, s + "u1", null, 1, text),
          tool(
              s,
              s + "a1",
              s + "u1",
              2,
              s + "t1",
              "Bash",
              "{\"command\":\"echo x > /w/" + text + "\",\"description\":\"" + text + "\"}"),
          result(s, s + "r1", s + "a1", 3, s + "t1")
              .replace("\"content\":\"ok\"", "\"is_error\":true,\"content\":\"" + text + "\""),
          tool(
              s,
              s + "a2",
              s + "r1",
              4,
              s + "t2",
              "Task",
              "{\"description\":\"" + text + "\",\"prompt\":\"" + text + "\"}"),
          result(s, s + "r2", s + "a2", 5, s + "t2"),
          tool(s, s + "a3", s + "r2", 6, s + "t3", "Write", "{\"file_path\":\"/w/" + text + "\"}"),
          result(s, s + "r3", s + "a3", 7, s + "t3"));
    }

    assertThat(index(false).sessionsIndexed()).isEqualTo(2);

    List<String> stored = new ArrayList<>();
    stored.addAll(query("SELECT title FROM session"));
    stored.addAll(query("SELECT input_digest FROM tool_call"));
    stored.addAll(query("SELECT error_head FROM tool_call WHERE is_error"));
    stored.addAll(query("SELECT description FROM bash_cmd"));
    stored.addAll(query("SELECT message_head FROM error_event"));
    stored.addAll(query("SELECT abs_path FROM file_event"));
    assertThat(stored)
        .hasSize(16)
        .allSatisfy(
            value -> {
              assertThat(value).contains("\uD83D\uDE00");
              // an unpaired surrogate cannot be encoded
              assertThat(StandardCharsets.UTF_8.newEncoder().canEncode(value)).isTrue();
            });
  }

  @Test
  void nullFieldsDoNotStopASession() throws Exception {
    write(
        "p",
        "s1.jsonl",
        user("s1", "u1", null, 1, "go"),
        user("s1", "u2", "u1", 2, "x").replace("\"content\":\"x\"", "\"content\":null"),
        user("s1", "u3", "u2", 3, "x")
            .replace("\"content\":\"x\"", "\"content\":[{\"type\":\"text\",\"text\":null},null]"),
        user("s1", "u4", "u3", 4, "x").replace("\"cwd\":\"/w\"", "\"cwd\":null"),
        tool("s1", "a1", "u4", 5, "t1", "Bash", "{\"command\":null,\"description\":null}"),
        result("s1", "r1", "a1", 6, "t1").replace("\"content\":\"ok\"", "\"content\":null"),
        tool("s1", "a2", "r1", 7, "t2", "Write", "{\"file_path\":null,\"content\":null}"),
        tool("s1", "a3", "a2", 8, "t3", "Edit", "null"),
        call("s1", "a4", "a3", 9, "t4").replace("\"model\":\"claude-x\"", "\"model\":null"),
        call("s1", "a5", "a4", 10, "t5")
            .replace("{\"input_tokens\":10,\"output_tokens\":5}", "null"));

    assertThat(index(false).sessionsIndexed()).isEqualTo(1);

    assertThat(query("SELECT tool_use_id FROM tool_call ORDER BY 1"))
        .containsExactly("t1", "t2", "t3", "t4", "t5");
  }

  private static String tool(
      String session,
      String uuid,
      String parent,
      int minute,
      String id,
      String name,
      String input) {
    return call(session, uuid, parent, minute, id)
        .replace(
            "\"name\":\"Bash\",\"input\":{\"command\":\"ls\"}",
            "\"name\":\"" + name + "\",\"input\":" + input);
  }

  @Test
  void oneSessionIdInTwoProjectsIsOneSession() throws Exception {
    write("a", "s1.jsonl", user("s1", "u1", null, 1, "go"), call("s1", "a1", "u1", 2, "t1"));
    Path second =
        write("b", "s1.jsonl", user("s1", "u1", null, 1, "go"), call("s1", "a2", "u1", 3, "t2"));

    assertThat(index(false).sessionsIndexed()).isEqualTo(1);
    assertThat(index(false).sessionsUnchanged()).isEqualTo(1);
    assertThat(query("SELECT tool_use_id FROM tool_call ORDER BY 1")).containsExactly("t1", "t2");

    Files.delete(second);
    index(true);
    assertThat(query("SELECT tool_use_id FROM tool_call ORDER BY 1")).containsExactly("t1", "t2");
  }

  @Test
  void copiedEntriesOfAResumedSessionCountOnce() throws Exception {
    String prompt = user("s1", "u1", null, 1, "go");
    String first = call("s1", "a1", "u1", 2, "t1");
    write("p", "s1.jsonl", prompt, first);
    write(
        "p",
        "s2.jsonl",
        prompt,
        first,
        user("s2", "u2", "a1", 3, "more"),
        call("s2", "a2", "u2", 4, "t2"));

    index(false);

    assertThat(query("SELECT tool_use_id FROM tool_call ORDER BY 1")).containsExactly("t1", "t2");
    assertThat(query("SELECT SUM(input_tokens) FROM session")).containsExactly("20");
    assertThat(query("SELECT parent_session_id FROM session WHERE session_id = 's2'"))
        .containsExactly("s1");
    assertThat(query("SELECT title FROM session WHERE session_id = 's2'")).containsExactly("go");
  }

  @Test
  void parentFoundOnlyByADanglingUuidDoesNotDependOnTheOrder() throws Exception {
    // the successor sorts first
    write("p", "a-next.jsonl", user("a-next", "u2", "a1", 3, "more"));
    write(
        "p",
        "z-first.jsonl",
        user("z-first", "u1", null, 1, "go"),
        call("z-first", "a1", "u1", 2, "t1"));

    index(false);

    assertThat(query("SELECT parent_session_id FROM session WHERE session_id = 'a-next'"))
        .containsExactly("z-first");
  }

  @Test
  void olderExtractorVersionIsReadAgain() throws Exception {
    Path main = write("p", "s1.jsonl", call("s1", "a1", null, 2, "t1"));
    index(false);
    db.inTransaction(
        c -> {
          try (Statement st = c.createStatement()) {
            return st.executeUpdate("UPDATE session SET extractor_version = 0");
          }
        });
    // the original is gone: the archive is read
    Files.delete(main);

    assertThat(index(false).sessionsIndexed()).isEqualTo(1);
    assertThat(index(false).sessionsIndexed()).isZero();
  }

  @Test
  void interruptedRebuildIsCompletedByTheNextRun() throws Exception {
    Path main = write("p", "s1.jsonl", call("s1", "a1", null, 2, "t1"));
    index(false);
    Files.delete(main);
    // what a killed rebuild leaves: the marker, and the data gone
    db.inTransaction(
        c -> {
          try (Statement st = c.createStatement()) {
            for (String table : Indexer.REBUILD_DELETE_ORDER) {
              st.executeUpdate("DELETE FROM " + table);
            }
            return st.executeUpdate(
                "INSERT INTO app_setting (name, setting) VALUES ('rebuild_pending', 'true')");
          }
        });

    index(false);

    assertThat(query("SELECT tool_use_id FROM tool_call")).containsExactly("t1");
    assertThat(query("SELECT encoded_dir FROM project")).containsExactly("p");
    assertThat(query("SELECT name FROM app_setting WHERE name = 'rebuild_pending'")).isEmpty();
  }
}
