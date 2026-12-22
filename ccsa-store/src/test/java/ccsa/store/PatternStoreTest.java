package ccsa.store;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.context.ExtractContext;
import ccsa.core.context.FileSystemRepoRootResolver;
import ccsa.core.extract.ExtractorRegistry;
import ccsa.core.extract.FileRule;
import ccsa.core.extract.FileRules;
import ccsa.core.pattern.MatchMode;
import ccsa.core.pattern.PatternCompiler;
import ccsa.core.pattern.PatternDef;
import ccsa.core.pattern.PatternLibrary;
import ccsa.core.pattern.PatternSet;
import ccsa.core.pattern.ResultFilter;
import ccsa.core.pattern.Syntax;
import ccsa.core.session.Session;
import ccsa.core.session.SessionAssembler;
import ccsa.core.session.SourceFile;
import com.fasterxml.jackson.databind.ObjectMapper;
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

class PatternStoreTest {

  private static final String SESSION_ID = "s1";

  /** A main-chain session with a Bash call that succeeds and a Write call that fails. */
  private static final String JSONL =
      """
      {"type":"user","uuid":"u1","sessionId":"s1","cwd":"/work/demo","timestamp":"2026-01-01T10:00:00Z","version":"2.0.1","message":{"role":"user","content":"list files"}}
      {"type":"assistant","uuid":"a1","parentUuid":"u1","sessionId":"s1","timestamp":"2026-01-01T10:00:01Z","version":"2.0.1","message":{"role":"assistant","id":"msg_1","model":"claude-test","content":[{"type":"tool_use","id":"t1","name":"Bash","input":{"command":"ls > out.txt","description":"list"}}],"usage":{"input_tokens":10,"output_tokens":5}}}
      {"type":"user","uuid":"u2","parentUuid":"a1","sessionId":"s1","timestamp":"2026-01-01T10:00:02Z","version":"2.0.1","message":{"role":"user","content":[{"type":"tool_result","tool_use_id":"t1","content":"out.txt"}]}}
      {"type":"assistant","uuid":"a2","parentUuid":"u2","sessionId":"s1","timestamp":"2026-01-01T10:00:03Z","version":"2.0.1","message":{"role":"assistant","id":"msg_2","model":"claude-test","content":[{"type":"tool_use","id":"t2","name":"Write","input":{"file_path":"/work/demo/a.txt","content":"x"}}],"usage":{"input_tokens":12,"output_tokens":7}}}
      {"type":"user","uuid":"u3","parentUuid":"a2","sessionId":"s1","timestamp":"2026-01-01T10:00:04Z","version":"2.0.1","message":{"role":"user","content":[{"type":"tool_result","tool_use_id":"t2","is_error":true,"content":"boom"}]}}
      {"type":"assistant","uuid":"a3","parentUuid":"u3","sessionId":"s1","timestamp":"2026-01-01T10:00:05Z","version":"2.0.1","message":{"role":"assistant","id":"msg_3","model":"claude-test","content":[{"type":"text","text":"done"}],"usage":{"input_tokens":14,"output_tokens":2}}}
      """;

  @TempDir Path dir;

  private Session session() throws IOException {
    Path file = dir.resolve(SESSION_ID + ".jsonl");
    Files.writeString(file, JSONL);
    return SessionAssembler.assemble(SESSION_ID, List.of(SourceFile.read(file)));
  }

  private static ExtractContext context() {
    return ExtractContext.of(
        "/home/nobody",
        "/home/nobody/.claude",
        new FileSystemRepoRootResolver(),
        Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
  }

  /** A glob pattern on every tool, or on the one tool named, with the given priority. */
  private static PatternDef def(String name, String tool, int priority) {
    return new PatternDef(
        name, null, tool, Syntax.GLOB, "*", null, ResultFilter.ANY, priority, true, 1);
  }

  private static PatternSet set(PatternDef... defs) {
    return PatternCompiler.compile(List.of(defs), MatchMode.FIRST);
  }

  private static List<String> rows(Database db, String sql) throws SQLException {
    List<String> out = new ArrayList<>();
    try (Connection c = db.dataSource().getConnection();
        Statement st = c.createStatement();
        ResultSet rs = st.executeQuery(sql)) {
      int n = rs.getMetaData().getColumnCount();
      while (rs.next()) {
        StringBuilder line = new StringBuilder();
        for (int i = 1; i <= n; i++) {
          line.append(i > 1 ? "|" : "").append(rs.getString(i));
        }
        out.add(line.toString());
      }
    }
    return out;
  }

  private static final String MATCHES_SQL =
      "SELECT t.tool_use_id, p.name, m.pattern_version FROM tool_call_match m"
          + " JOIN tool_call t ON t.id = m.tool_call_id JOIN pattern p ON p.id = m.pattern_id"
          + " ORDER BY 1, 2";

  private static final String STATS_SQL =
      "SELECT p.name, d.\"day\", d.calls, d.errors, d.bytes FROM pattern_stat_day d"
          + " JOIN pattern p ON p.id = d.pattern_id ORDER BY 1, 2";

  @Test
  void rematchOfOnePatternEqualsFullReindex() throws Exception {
    Session session = session();
    ExtractorRegistry registry = ExtractorRegistry.load();
    PatternDef any = def("any", "*", 0);
    PatternDef bash = def("bash", "Bash", 5);
    PatternSet before = set(any);
    PatternSet after = set(any, bash);

    try (Database incremental = Database.open(dir.resolve("incremental"));
        Database full = Database.open(dir.resolve("full"))) {
      new IngestWriter(incremental).ingest(session, registry, context(), List.of(), before);
      PatternStore.RematchStats stats = PatternStore.rematch(incremental, after, "bash");

      new IngestWriter(full).ingest(session, registry, context(), List.of(), after);

      assertThat(stats.callsScanned()).isEqualTo(2);
      assertThat(stats.callsChanged()).isEqualTo(1);
      assertThat(rows(incremental, MATCHES_SQL))
          .containsExactly("t1|bash|1", "t2|any|1")
          .isEqualTo(rows(full, MATCHES_SQL));
      assertThat(rows(incremental, STATS_SQL)).isEqualTo(rows(full, STATS_SQL));
      assertThat(rows(full, STATS_SQL)).isNotEmpty();
    }
  }

  @Test
  void rematchStatisticsEqualTheSqlAggregateUsedAtIngest() throws Exception {
    String stats =
        "SELECT pattern_id, project_id, \"day\", calls, errors, p50, p95, bytes"
            + " FROM pattern_stat_day ORDER BY 1, 2, 3";
    try (Database db = Database.open(dir.resolve("percentiles"))) {
      try (Connection c = db.dataSource().getConnection();
          Statement st = c.createStatement()) {
        st.execute("INSERT INTO project (encoded_dir) VALUES ('p')");
        st.execute("INSERT INTO session (session_id, project_id) SELECT 's', id FROM project");
        // Several days, uneven latencies with gaps and errors.
        st.execute(
            "INSERT INTO tool_call (tool_use_id, session_id, tool, input, status, is_error,"
                + " latency_ms, result_bytes, ts) SELECT 't' || X, 's', 'Bash', JSON '{\"command\":\"ls\"}', 'OK',"
                + " MOD(X, 7) = 0, CASE WHEN MOD(X, 11) = 0 THEN NULL ELSE MOD(X * X, 9973) END,"
                + " X, DATEADD('HOUR', X, TIMESTAMP WITH TIME ZONE '2026-01-01 00:00:00Z')"
                + " FROM SYSTEM_RANGE(1, 200)");
      }
      PatternStore.rematch(db, set(def("any", "*", 0)), "any");
      List<String> fromRematch = rows(db, stats);

      try (Connection c = db.dataSource().getConnection()) {
        PatternStore.refreshStatsForDays(c, PatternStore.statDaysOf(c, "s"));
      }

      assertThat(fromRematch).hasSizeGreaterThan(5).isEqualTo(rows(db, stats));
    }
  }

  @Test
  void rematchAfterDeletionRemovesTheMatchesOfThePattern() throws Exception {
    Session session = session();
    ExtractorRegistry registry = ExtractorRegistry.load();
    PatternDef any = def("any", "*", 0);
    PatternDef bash = def("bash", "Bash", 5);

    try (Database db = Database.open(dir.resolve("deleted"));
        Database reference = Database.open(dir.resolve("reference"))) {
      new IngestWriter(db).ingest(session, registry, context(), List.of(), set(any, bash));
      PatternStore.rematch(db, set(any), "bash");

      new IngestWriter(reference).ingest(session, registry, context(), List.of(), set(any));

      assertThat(rows(db, MATCHES_SQL)).containsExactly("t1|any|1", "t2|any|1");
      assertThat(rows(db, MATCHES_SQL)).isEqualTo(rows(reference, MATCHES_SQL));
    }
  }

  @Test
  void backgroundRematchJobTracksProgressAndEqualsFullReindex() throws Exception {
    Session session = session();
    ExtractorRegistry registry = ExtractorRegistry.load();
    PatternDef any = def("any", "*", 0);
    PatternDef bash = def("bash", "Bash", 5);

    try (Database job = Database.open(dir.resolve("job"));
        Database full = Database.open(dir.resolve("job-full"))) {
      new IngestWriter(job).ingest(session, registry, context(), List.of(), set(any));
      RematchJobs.Started<PatternStore.RematchStats> started =
          RematchJobs.start(job, set(any, bash), "bash");
      PatternStore.RematchStats stats = started.result().get();

      new IngestWriter(full).ingest(session, registry, context(), List.of(), set(any, bash));

      RematchJobs.JobStatus status = RematchJobs.status(job, started.jobId()).orElseThrow();
      assertThat(status.kind()).isEqualTo(RematchJobs.KIND);
      assertThat(status.state()).isEqualTo(RematchJobs.DONE);
      assertThat(status.total()).isEqualTo(2);
      assertThat(status.progress()).isEqualTo(stats.callsScanned()).isEqualTo(2);
      assertThat(status.error()).isNull();
      assertThat(rows(job, MATCHES_SQL))
          .containsExactly("t1|bash|1", "t2|any|1")
          .isEqualTo(rows(full, MATCHES_SQL));
      assertThat(rows(job, STATS_SQL)).isEqualTo(rows(full, STATS_SQL));
    }
  }

  @Test
  void patternStatViewCountsCallsErrorsAndInterruptionsPerPattern() throws Exception {
    PatternDef any = def("any", "*", 0);
    PatternDef bash = def("bash", "Bash", 5);

    try (Database db = Database.open(dir.resolve("view"))) {
      new IngestWriter(db)
          .ingest(session(), ExtractorRegistry.load(), context(), List.of(), set(any, bash));

      // FIRST mode: t1 (Bash, ok) is bash's; t2 (Write, error) falls to any.
      assertThat(
              rows(
                  db,
                  "SELECT pattern_name, calls, sessions, errors, interrupted FROM"
                      + " pattern_stat ORDER BY 1"))
          .containsExactly("any|1|1|1|0", "bash|1|1|0|0");
    }
  }

  @Test
  void reingestReplacesTheToolCallSequenceOfTheSession() throws Exception {
    String sql =
        "SELECT t.tool_use_id, q.seq, q.token_share, q.model FROM tool_call_sequence q"
            + " JOIN tool_call t ON t.id = q.tool_call_id ORDER BY 1";
    try (Database db = Database.open(dir.resolve("sequence"))) {
      IngestWriter writer = new IngestWriter(db);
      for (int run = 0; run < 2; run++) {
        writer.ingest(session(), ExtractorRegistry.load(), context(), List.of());

        assertThat(rows(db, sql)).containsExactly("t1|1|5.0|claude-test", "t2|2|7.0|claude-test");
      }
    }
  }

  @Test
  void rebuildDeleteOrderClearsStatsBeforeTheProjectsTheyReference() throws Exception {
    try (Database db = Database.open(dir.resolve("rebuild"))) {
      PatternStore.seedBuiltins(db);
      new IngestWriter(db)
          .ingest(
              session(), ExtractorRegistry.load(), context(), List.of(), set(def("any", "*", 0)));
      assertThat(Integer.parseInt(rows(db, "SELECT COUNT(*) FROM pattern_stat_day").get(0)))
          .isPositive();

      try (Connection c = db.dataSource().getConnection();
          Statement st = c.createStatement()) {
        for (String table : Indexer.REBUILD_DELETE_ORDER) {
          st.executeUpdate("DELETE FROM " + table);
        }
      }
      assertThat(rows(db, "SELECT COUNT(*) FROM pattern_stat_day")).containsExactly("0");
    }
  }

  @Test
  void patternStatViewCountsRetriesAndAttributedTokens() throws Exception {
    try (Database db = Database.open(dir.resolve("retries"))) {
      new IngestWriter(db)
          .ingest(
              session(), ExtractorRegistry.load(), context(), List.of(), set(def("any", "*", 0)));

      // t1 succeeds, t2 fails: nothing is retried yet. Each message has one call.
      String sql = "SELECT retries, attributed_tokens_estimate FROM pattern_stat";
      assertThat(rows(db, sql)).containsExactly("0|12");

      try (Connection c = db.dataSource().getConnection();
          Statement st = c.createStatement()) {
        st.executeUpdate("UPDATE tool_call SET is_error = (tool_use_id = 't1')");
      }
      assertThat(rows(db, sql)).containsExactly("1|12");
    }
  }

  @Test
  void fileRuleChangeRedetectsFilesLikeAFullReindex() throws Exception {
    Session session = session();
    ExtractorRegistry registry = ExtractorRegistry.load();
    List<FileRule> rules =
        FileRules.parse(
            List.of(
                new ObjectMapper()
                    .createObjectNode()
                    .put("pattern", "Bash(ls:*)")
                    .put("kind", "read")
                    .put("from", "output")));
    ExtractContext without = context();
    ExtractContext with = without.withFileRules(rules);
    Path file = dir.resolve(SESSION_ID + ".jsonl");
    List<IngestWriter.SourceFileState> files =
        List.of(
            new IngestWriter.SourceFileState(
                file.toString(), SESSION_ID, null, Files.size(file), Instant.EPOCH, 0, null));
    String events = "SELECT tool_use_id, abs_path, kind, source FROM file_event ORDER BY 1, 2, 3";
    String dirs =
        "SELECT p.rel_path, d.kind, d.events, d.distinct_files FROM dir_stat d"
            + " JOIN path p ON p.id = d.path_id ORDER BY 1, 2";

    try (Database db = Database.open(dir.resolve("files"));
        Database full = Database.open(dir.resolve("files-full"));
        Database none = Database.open(dir.resolve("files-none"))) {
      new IngestWriter(db).ingest(session, registry, without, files);
      new IngestWriter(full).ingest(session, registry, with, files);
      new IngestWriter(none).ingest(session, registry, without, files);
      assertThat(rows(full, events)).isNotEqualTo(rows(none, events));

      RematchJobs.Started<FileRuleRematch.Stats> started =
          RematchJobs.startFileRules(db, with, rules);
      assertThat(started.result().get()).isEqualTo(new FileRuleRematch.Stats(2, 1, 0));
      assertThat(rows(db, events)).isEqualTo(rows(full, events));
      assertThat(rows(db, dirs)).isEqualTo(rows(full, dirs));

      // Deleting the rule gives back the state without it.
      FileRuleRematch.rematch(db, without, rules, n -> {});
      assertThat(rows(db, events)).isEqualTo(rows(none, events));
      assertThat(rows(db, dirs)).isEqualTo(rows(none, dirs));
    }
  }

  @Test
  void seedBuiltinsStoresTheBuiltinPackOnce() throws Exception {
    try (Database db = Database.open(dir.resolve("seeded"))) {
      PatternStore.seedBuiltins(db);
      PatternStore.seedBuiltins(db);

      List<String> builtin =
          rows(db, "SELECT COUNT(*), SUM(CASE WHEN builtin THEN 1 ELSE 0 END) FROM pattern");
      String[] counts = builtin.get(0).split("\\|");
      assertThat(Integer.parseInt(counts[0])).isPositive();
      assertThat(counts[0]).isEqualTo(counts[1]);
    }
  }

  @Test
  void seedingKeepsABuiltinEditedThroughTheApi() throws Exception {
    try (Database db = Database.open(dir.resolve("edited"))) {
      PatternStore.seedBuiltins(db);
      PatternDef original = PatternLibrary.builtinFile().patterns().get(0);
      long id = PatternCatalog.findByName(db, original.name()).orElseThrow().id();
      PatternCatalog.update(db, id, disabled(original));

      PatternStore.seedBuiltins(db);

      PatternCatalog.Stored after = PatternCatalog.find(db, id).orElseThrow();
      assertThat(after.def().enabled()).isFalse();
      assertThat(after.builtin()).isFalse();
    }
  }

  @Test
  void seedingDoesNotRecreateABuiltinDeletedThroughTheApi() throws Exception {
    try (Database db = Database.open(dir.resolve("deleted"))) {
      PatternStore.seedBuiltins(db);
      PatternDef original = PatternLibrary.builtinFile().patterns().get(0);
      long id = PatternCatalog.findByName(db, original.name()).orElseThrow().id();
      PatternCatalog.delete(db, id);

      PatternStore.seedBuiltins(db);

      assertThat(PatternCatalog.findByName(db, original.name())).isEmpty();
    }
  }

  private static PatternDef disabled(PatternDef d) {
    return new PatternDef(
        d.name(),
        d.group(),
        d.tool(),
        d.syntax(),
        d.expression(),
        d.field(),
        d.resultFilter(),
        d.priority(),
        false,
        d.version());
  }
}
