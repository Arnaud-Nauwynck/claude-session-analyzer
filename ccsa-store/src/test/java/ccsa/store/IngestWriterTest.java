package ccsa.store;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.context.ExtractContext;
import ccsa.core.context.FileSystemRepoRootResolver;
import ccsa.core.extract.Extractor;
import ccsa.core.extract.ExtractorRegistry;
import ccsa.core.session.Session;
import ccsa.core.session.SessionAssembler;
import ccsa.core.session.SourceFile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IngestWriterTest {

  private static final String SESSION_ID = "s1";

  /** A small main-chain session: a prompt, a Bash call, a Write call that fails, a reply. */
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

  @Test
  void ingestWritesExtractRowsAndCountsMatchTheExtractors() throws Exception {
    Session session = session();
    ExtractorRegistry registry = ExtractorRegistry.load();
    try (Database db = Database.open(dir.resolve("home"))) {
      IngestWriter.IngestStats stats =
          new IngestWriter(db).ingest(session, registry, context(), List.of());

      assertThat(stats.sessionId()).isEqualTo(SESSION_ID);
      assertThat(stats.rowsByTable()).containsEntry("session", 1);
      for (Extractor<?> e : registry.all()) {
        String table = IngestWriter.TABLE_OF_ROW.get(e.rowType());
        if (table == null || table.equals("session")) {
          continue;
        }
        long expected = e.extract(session, context()).count();
        assertThat(stats.rowsByTable())
            .as("rows of %s", e.id())
            .containsEntry(table, (int) expected);
        assertThat(countRows(db, table, SESSION_ID)).as("table %s", table).isEqualTo(expected);
      }
      assertThat(countRows(db, "session", SESSION_ID)).isEqualTo(1);
      assertThat(countRows(db, "tool_call", SESSION_ID)).isEqualTo(2);
      assertThat(countRows(db, "bash_cmd", SESSION_ID)).isEqualTo(1);
      assertThat(countRows(db, "assistant_turn", SESSION_ID)).isEqualTo(3);
      assertThat(countRows(db, "error_event", SESSION_ID)).isGreaterThanOrEqualTo(1);
    }
  }

  @Test
  void ingestingTheSameSessionTwiceLeavesIdenticalContents() throws Exception {
    Session session = session();
    ExtractorRegistry registry = ExtractorRegistry.load();
    try (Database db = Database.open(dir.resolve("home"))) {
      IngestWriter writer = new IngestWriter(db);
      IngestWriter.SourceFileState file =
          new IngestWriter.SourceFileState(
              dir.resolve(SESSION_ID + ".jsonl").toString(),
              SESSION_ID,
              null,
              JSONL.length(),
              Instant.EPOCH,
              JSONL.length(),
              "hash");
      writer.ingest(session, registry, context(), List.of(file));
      Map<String, List<String>> first = dumpAll(db);

      IngestWriter.IngestStats again = writer.ingest(session, registry, context(), List.of(file));
      Map<String, List<String>> second = dumpAll(db);

      assertThat(again.sessionFiles()).isEqualTo(1);
      assertThat(second).isEqualTo(first);
    }
  }

  @Test
  void reingestingReplacesRowsInsteadOfAppending() throws Exception {
    Session session = session();
    ExtractorRegistry registry = ExtractorRegistry.load();
    try (Database db = Database.open(dir.resolve("home"))) {
      IngestWriter writer = new IngestWriter(db);
      writer.ingest(session, registry, context(), List.of());
      writer.ingest(session, registry, context(), List.of());
      assertThat(countRows(db, "session", SESSION_ID)).isEqualTo(1);
      assertThat(countRows(db, "tool_call", SESSION_ID)).isEqualTo(2);
    }
  }

  private static long countRows(Database db, String table, String sessionId) throws Exception {
    try (Connection c = db.dataSource().getConnection();
        var ps = c.prepareStatement("SELECT COUNT(*) FROM " + table + " WHERE session_id = ?")) {
      ps.setString(1, sessionId);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getLong(1);
      }
    }
  }

  /** Every table's rows as text, sorted, without the identity column {@code id}. */
  private static Map<String, List<String>> dumpAll(Database db) throws Exception {
    Map<String, List<String>> out = new java.util.TreeMap<>();
    for (String table : IngestWriter.TABLE_OF_ROW.values().stream().distinct().toList()) {
      out.put(table, dump(db, table));
    }
    out.put("agent", dump(db, "agent"));
    out.put("project", dump(db, "project"));
    out.put("session_file", dump(db, "session_file"));
    return out;
  }

  private static List<String> dump(Database db, String table) throws Exception {
    List<String> lines = new ArrayList<>();
    try (Connection c = db.dataSource().getConnection();
        Statement st = c.createStatement();
        ResultSet rs = st.executeQuery("SELECT * FROM " + table)) {
      ResultSetMetaData md = rs.getMetaData();
      while (rs.next()) {
        List<String> cells = new ArrayList<>();
        for (int i = 1; i <= md.getColumnCount(); i++) {
          if (!md.getColumnName(i).equalsIgnoreCase("id")) {
            cells.add(md.getColumnName(i) + "=" + rs.getString(i));
          }
        }
        lines.add(cells.stream().collect(Collectors.joining("|")));
      }
    }
    lines.sort(String::compareTo);
    return lines;
  }
}
