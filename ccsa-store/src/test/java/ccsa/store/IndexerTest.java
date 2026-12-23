package ccsa.store;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.context.ExtractContext;
import ccsa.core.context.FileSystemRepoRootResolver;
import ccsa.core.extract.ExtractorRegistry;
import ccsa.core.pattern.PatternDef;
import ccsa.core.pattern.ResultFilter;
import ccsa.core.pattern.Syntax;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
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

class IndexerTest {

  private static final String S1_LINES =
      """
      {"type":"user","uuid":"u1","sessionId":"s1","cwd":"/work/demo","timestamp":"2026-01-01T10:00:00Z","version":"2.0.1","message":{"role":"user","content":"list files"}}
      {"type":"assistant","uuid":"a1","parentUuid":"u1","sessionId":"s1","timestamp":"2026-01-01T10:00:01Z","version":"2.0.1","message":{"role":"assistant","id":"msg_1","model":"claude-test","content":[{"type":"tool_use","id":"t1","name":"Bash","input":{"command":"ls > out.txt","description":"list"}}],"usage":{"input_tokens":10,"output_tokens":5}}}
      {"type":"user","uuid":"u2","parentUuid":"a1","sessionId":"s1","timestamp":"2026-01-01T10:00:02Z","version":"2.0.1","message":{"role":"user","content":[{"type":"tool_result","tool_use_id":"t1","content":"out.txt"}]}}
      {"type":"assistant","uuid":"a2","parentUuid":"u2","sessionId":"s1","timestamp":"2026-01-01T10:00:03Z","version":"2.0.1","message":{"role":"assistant","id":"msg_2","model":"claude-test","content":[{"type":"text","text":"done"}],"usage":{"input_tokens":14,"output_tokens":2}}}
      """;

  private static final String S1_APPENDED_LINE =
      """
      {"type":"user","uuid":"u3","parentUuid":"a2","sessionId":"s1","timestamp":"2026-01-01T10:00:04Z","version":"2.0.1","message":{"role":"user","content":"again"}}
      """;

  private static final String S2_LINES =
      """
      {"type":"user","uuid":"x1","sessionId":"s2","cwd":"/work/other","timestamp":"2026-01-02T09:00:00Z","version":"2.0.1","message":{"role":"user","content":"hello"}}
      {"type":"assistant","uuid":"x2","parentUuid":"x1","sessionId":"s2","timestamp":"2026-01-02T09:00:01Z","version":"2.0.1","message":{"role":"assistant","id":"msg_x","model":"claude-test","content":[{"type":"text","text":"hi"}],"usage":{"input_tokens":3,"output_tokens":1}}}
      """;

  private static final String SUBAGENT_LINES =
      """
      {"type":"user","uuid":"sa1","sessionId":"s1","isSidechain":true,"agentId":"abc","timestamp":"2026-01-01T10:00:01Z","version":"2.0.1","message":{"role":"user","content":"sub task"}}
      """;

  @TempDir Path dir;
  private Path configDir;
  private Path s1;
  private Path s2;

  private static ExtractContext context() {
    return ExtractContext.of(
        "/home/nobody",
        "/home/nobody/.claude",
        new FileSystemRepoRootResolver(),
        Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
  }

  private void writeCorpus() throws IOException {
    configDir = dir.resolve("claude");
    Path project = configDir.resolve("projects").resolve("-work-demo");
    Files.createDirectories(project.resolve("s1").resolve("subagents"));
    s1 = project.resolve("s1.jsonl");
    s2 = project.resolve("s2.jsonl");
    Files.writeString(s1, S1_LINES);
    Files.writeString(s2, S2_LINES);
    Files.writeString(
        project.resolve("s1").resolve("subagents").resolve("agent-abc.jsonl"), SUBAGENT_LINES);
  }

  private Indexer.Report run(Database db, boolean rebuild, List<String> log) throws IOException {
    return new Indexer(db, ExtractorRegistry.load(), context(), 2)
        .index(configDir, rebuild, log::add);
  }

  private static long count(Database db, String sql) throws SQLException {
    try (Connection c = db.dataSource().getConnection();
        Statement st = c.createStatement();
        ResultSet rs = st.executeQuery(sql)) {
      rs.next();
      return rs.getLong(1);
    }
  }

  @Test
  void indexClassifiesCallsWithBuiltinAndStoredPatterns() throws Exception {
    writeCorpus();
    Files.writeString(s1, S1_LINES.replace("ls > out.txt", "git status"));
    try (Database db = Database.open(dir.resolve("home"))) {
      run(db, false, new ArrayList<>());
      String matched =
          "SELECT COUNT(*) FROM tool_call_match m JOIN pattern p ON p.id = m.pattern_id";
      assertThat(count(db, matched + " WHERE p.builtin")).isEqualTo(1);
      assertThat(count(db, "SELECT SUM(calls) FROM pattern_stat_day")).isEqualTo(1);

      // A pattern created through the API outranks the built-in one; a disabled one is ignored.
      PatternCatalog.insert(db, glob("mine", 1000, true));
      PatternCatalog.insert(db, glob("off", 2000, false));
      run(db, true, new ArrayList<>());
      assertThat(count(db, matched + " WHERE p.name = 'mine'")).isEqualTo(1);
      assertThat(count(db, "SELECT COUNT(*) FROM tool_call_match")).isEqualTo(1);
    }
  }

  private static PatternDef glob(String name, int priority, boolean enabled) {
    return new PatternDef(
        name, null, "Bash", Syntax.GLOB, "*", null, ResultFilter.ANY, priority, enabled, 1);
  }

  @Test
  void firstRunIndexesEverySessionAndSecondRunSkipsAll() throws Exception {
    writeCorpus();
    try (Database db = Database.open(dir.resolve("home"))) {
      List<String> log = new ArrayList<>();
      Indexer.Report first = run(db, false, log);
      assertThat(first.sessionsFound()).isEqualTo(2);
      assertThat(first.sessionsIndexed()).isEqualTo(2);
      assertThat(first.sessionsUnchanged()).isZero();
      assertThat(first.sessionsFailed()).isZero();
      assertThat(first.files()).isEqualTo(3);
      assertThat(first.errors()).isEmpty();
      assertThat(log).hasSize(2);
      assertThat(count(db, "SELECT COUNT(*) FROM session")).isEqualTo(2);
      assertThat(count(db, "SELECT COUNT(*) FROM session_file")).isEqualTo(3);
      // The subagent file is parsed with s1, but it is linked to an agent row only when a
      // tool_result names its agentId, which this fixture does not have: the main agent only.
      assertThat(count(db, "SELECT COUNT(*) FROM agent WHERE session_id = 's1'")).isEqualTo(1);
      assertThat(count(db, "SELECT COUNT(*) FROM tool_call WHERE session_id = 's1'")).isEqualTo(1);

      Indexer.Report second = run(db, false, new ArrayList<>());
      assertThat(second.sessionsIndexed()).isZero();
      assertThat(second.sessionsUnchanged()).isEqualTo(2);
      assertThat(count(db, "SELECT COUNT(*) FROM ingest_run")).isEqualTo(2);
    }
  }

  @Test
  void dirStatsAreRefreshedAtTheEndOfTheRunAndRepairedByTheNextOne() throws Exception {
    writeCorpus();
    try (Database db = Database.open(dir.resolve("home"))) {
      run(db, false, new ArrayList<>());
      String events = "SELECT COALESCE(SUM(events), 0) FROM dir_stat";
      long complete = count(db, events);
      assertThat(complete).isPositive();
      assertThat(count(db, "SELECT COUNT(*) FROM dir_dirty")).isZero();

      // As left by a run killed after its sessions were committed.
      try (Connection c = db.dataSource().getConnection();
          Statement st = c.createStatement()) {
        st.executeUpdate("DELETE FROM dir_stat");
        st.executeUpdate("DELETE FROM dir_total");
        st.executeUpdate("INSERT INTO dir_dirty (path_id) SELECT id FROM path");
      }
      assertThat(run(db, false, new ArrayList<>()).sessionsIndexed()).isZero();
      assertThat(count(db, events)).isEqualTo(complete);
      assertThat(count(db, "SELECT COUNT(*) FROM dir_dirty")).isZero();
    }
  }

  @Test
  void appendingLinesReindexesOnlyThatSession() throws Exception {
    writeCorpus();
    try (Database db = Database.open(dir.resolve("home"))) {
      run(db, false, new ArrayList<>());
      Files.writeString(s1, S1_APPENDED_LINE, java.nio.file.StandardOpenOption.APPEND);

      List<String> log = new ArrayList<>();
      Indexer.Report r = run(db, false, log);
      assertThat(r.sessionsIndexed()).isEqualTo(1);
      assertThat(r.sessionsUnchanged()).isEqualTo(1);
      assertThat(log).containsExactly("indexed s1 (2 files)");
      // Prompts of s1: u1, the subagent's sidechain prompt sa1, and the appended u3.
      assertThat(count(db, "SELECT COUNT(*) FROM prompt WHERE session_id = 's1'")).isEqualTo(3);
    }
  }

  @Test
  void truncatingAFileTriggersAFullReparse() throws Exception {
    writeCorpus();
    try (Database db = Database.open(dir.resolve("home"))) {
      run(db, false, new ArrayList<>());
      assertThat(count(db, "SELECT COUNT(*) FROM tool_call WHERE session_id = 's1'")).isEqualTo(1);

      // Keep the first line only: the file shrinks and the Bash call and its turn are gone.
      String firstLine = S1_LINES.lines().findFirst().orElseThrow() + "\n";
      Files.writeString(s1, firstLine);

      Indexer.Report r = run(db, false, new ArrayList<>());
      assertThat(r.sessionsIndexed()).isEqualTo(1);
      assertThat(count(db, "SELECT COUNT(*) FROM tool_call WHERE session_id = 's1'")).isZero();
      assertThat(count(db, "SELECT COUNT(*) FROM assistant_turn WHERE session_id = 's1'")).isZero();
      assertThat(count(db, "SELECT size FROM session_file WHERE path = '" + s1 + "'"))
          .isEqualTo(Files.size(s1));
    }
  }

  @Test
  void sameSizeRewriteIsDetectedByTheHeadHash() throws Exception {
    writeCorpus();
    try (Database db = Database.open(dir.resolve("home"))) {
      run(db, false, new ArrayList<>());
      // Same length, different content, and the old mtime restored: only the head hash differs.
      Instant before = Files.getLastModifiedTime(s2).toInstant();
      String rewritten = S2_LINES.replace("\"hello\"", "\"hellO\"");
      assertThat(rewritten).hasSize(S2_LINES.length());
      Files.writeString(s2, rewritten);
      Files.setLastModifiedTime(s2, java.nio.file.attribute.FileTime.from(before));

      Indexer.Report r = run(db, false, new ArrayList<>());
      assertThat(r.sessionsIndexed()).isEqualTo(1);
      assertThat(r.sessionsUnchanged()).isEqualTo(1);
    }
  }

  @Test
  void rebuildClearsAndReindexesEverything() throws Exception {
    writeCorpus();
    try (Database db = Database.open(dir.resolve("home"))) {
      run(db, false, new ArrayList<>());
      Indexer.Report r = run(db, true, new ArrayList<>());
      assertThat(r.rebuilt()).isTrue();
      assertThat(r.sessionsIndexed()).isEqualTo(2);
      assertThat(r.sessionsUnchanged()).isZero();
      assertThat(count(db, "SELECT COUNT(*) FROM session")).isEqualTo(2);
      assertThat(count(db, "SELECT COUNT(*) FROM tool_call WHERE session_id = 's1'")).isEqualTo(1);
    }
  }

  @Test
  void rebuildClearsTaskEvents() throws Exception {
    writeCorpus();
    Files.writeString(
        s1,
        S1_LINES
            .replace("\"name\":\"Bash\"", "\"name\":\"TodoWrite\"")
            .replace(
                "{\"command\":\"ls > out.txt\",\"description\":\"list\"}",
                "{\"todos\":[{\"content\":\"x\",\"status\":\"pending\",\"activeForm\":\"x\"}]}"));
    try (Database db = Database.open(dir.resolve("home"))) {
      run(db, false, new ArrayList<>());
      long events = count(db, "SELECT COUNT(*) FROM task_event");
      assertThat(events).isPositive();

      Indexer.Report r = run(db, true, new ArrayList<>());

      assertThat(r.sessionsIndexed()).isEqualTo(2);
      assertThat(r.sessionsFailed()).isZero();
      assertThat(count(db, "SELECT COUNT(*) FROM task_event")).isEqualTo(events);
    }
  }

  /** Reads the foreign keys of the migrated schema, so a table added later cannot be forgotten. */
  @Test
  void rebuildDeletesEveryReferencingTableBeforeItsParent() throws Exception {
    String foreignKeys =
        """
        SELECT LOWER(child.table_name), LOWER(parent.table_name)
        FROM information_schema.referential_constraints r
        JOIN information_schema.table_constraints child
          ON child.constraint_schema = r.constraint_schema
          AND child.constraint_name = r.constraint_name
        JOIN information_schema.table_constraints parent
          ON parent.constraint_schema = r.unique_constraint_schema
          AND parent.constraint_name = r.unique_constraint_name
        WHERE r.delete_rule <> 'CASCADE' AND child.table_name <> parent.table_name
        """;
    List<String> order = Indexer.REBUILD_DELETE_ORDER;
    List<String> checked = new ArrayList<>();
    try (Database db = Database.open(dir.resolve("home"));
        Connection c = db.dataSource().getConnection();
        Statement st = c.createStatement();
        ResultSet rs = st.executeQuery(foreignKeys)) {
      while (rs.next()) {
        String child = rs.getString(1);
        String parent = rs.getString(2);
        if (order.contains(parent)) {
          assertThat(order)
              .as("%s references %s", child, parent)
              .containsSubsequence(child, parent);
          checked.add(child + ">" + parent);
        }
      }
    }
    assertThat(checked).contains("task_event>session", "tool_call_match>tool_call", "path>project");
  }

  @Test
  void rebuildIndexesArchivedSessionsWhoseOriginalsAreGone() throws Exception {
    writeCorpus();
    Archive archive = new Archive(dir.resolve("archive"));
    Path subagent = s1.getParent().resolve("s1").resolve("subagents").resolve("agent-abc.jsonl");
    try (Database db = Database.open(dir.resolve("home"))) {
      new Indexer(db, ExtractorRegistry.load(), context(), 2, archive)
          .index(configDir, false, msg -> {});
      Files.delete(s1);
      Files.delete(s2);
      Files.delete(subagent);

      List<String> log = new ArrayList<>();
      Indexer.Report r =
          new Indexer(db, ExtractorRegistry.load(), context(), 2, archive)
              .index(configDir, true, log::add);

      assertThat(r.sessionsFound()).isEqualTo(2);
      assertThat(r.sessionsIndexed()).isEqualTo(2);
      assertThat(r.sessionsFailed()).isZero();
      assertThat(r.files()).isEqualTo(3);
      assertThat(count(db, "SELECT COUNT(*) FROM session")).isEqualTo(2);
      assertThat(count(db, "SELECT COUNT(*) FROM tool_call WHERE session_id = 's1'")).isEqualTo(1);
      // Rows are keyed by the live path, and point at the archive copy.
      assertThat(count(db, "SELECT COUNT(*) FROM session_file WHERE path = '" + s1 + "'"))
          .isEqualTo(1);
      assertThat(count(db, "SELECT COUNT(*) FROM session_file WHERE path = '" + subagent + "'"))
          .isEqualTo(1);
      assertThat(count(db, "SELECT COUNT(*) FROM session_file WHERE archived_path IS NULL"))
          .isZero();
      // The archived bytes are the original bytes, so the body is readable from the archive.
      byte[] body = BodyReader.readIndexed(db, s1, 0, S1_LINES.indexOf('\n'));
      assertThat(new String(body, java.nio.charset.StandardCharsets.UTF_8))
          .isEqualTo(S1_LINES.lines().findFirst().orElseThrow());
    }
  }

  @Test
  void anUnreadableSessionIsReportedAndDoesNotStopTheOthers() throws Exception {
    writeCorpus();
    Files.setPosixFilePermissions(s2, java.util.Set.of());
    org.junit.jupiter.api.Assumptions.assumeFalse(
        Files.isReadable(s2), "file stays readable (running as root), cannot test");
    try (Database db = Database.open(dir.resolve("home"))) {
      Indexer.Report r = run(db, false, new ArrayList<>());
      assertThat(r.sessionsIndexed()).isEqualTo(1);
      assertThat(r.sessionsFailed()).isEqualTo(1);
      assertThat(r.errors()).hasSize(1).first().asString().startsWith("s2: ");
      assertThat(count(db, "SELECT COUNT(*) FROM session WHERE session_id = 's1'")).isEqualTo(1);
    } finally {
      Files.setPosixFilePermissions(
          s2, java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"));
    }
  }

  @Test
  void sessionListFiltersByProjectAndSince() throws Exception {
    writeCorpus();
    try (Database db = Database.open(dir.resolve("home"))) {
      run(db, false, new ArrayList<>());
      assertThat(SessionQuery.list(db, null, null))
          .extracting(SessionQuery.SessionRow::id)
          .containsExactly("s2", "s1");
      assertThat(SessionQuery.list(db, "-work-demo", null)).hasSize(2);
      assertThat(SessionQuery.list(db, "-nope", null)).isEmpty();
      assertThat(SessionQuery.list(db, null, Instant.parse("2026-01-02T00:00:00Z")))
          .extracting(SessionQuery.SessionRow::id)
          .containsExactly("s2");
    }
  }

  @Test
  void discoverFindsMainFilesAndSubagents() throws IOException {
    writeCorpus();
    List<Indexer.SessionFiles> found = Indexer.discover(configDir);
    assertThat(found).extracting(Indexer.SessionFiles::sessionId).containsExactly("s1", "s2");
    assertThat(found.get(0).subagents()).hasSize(1);
    assertThat(Indexer.agentIdOf(found.get(0).subagents().get(0))).isEqualTo("abc");
    assertThat(Indexer.agentIdOf(found.get(0).main())).isNull();
  }
}
