package ccsa.store;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.context.ExtractContext;
import ccsa.core.extract.ExtractorRegistry;
import ccsa.core.session.Session;
import ccsa.core.session.SessionAssembler;
import ccsa.core.session.SourceFile;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PathStoreTest {

  private static final String SESSION_ID = "p1";

  /** Writes to src/a/b/X.java and src/a/Y.java, reads X again and one file outside the repo. */
  private static final String JSONL =
      """
      {"type":"user","uuid":"u1","sessionId":"p1","cwd":"/work/demo","timestamp":"2026-01-01T10:00:00Z","version":"2.0.1","message":{"role":"user","content":"edit"}}
      {"type":"assistant","uuid":"a1","parentUuid":"u1","sessionId":"p1","timestamp":"2026-01-01T10:00:01Z","version":"2.0.1","message":{"role":"assistant","id":"m1","model":"claude-test","content":[{"type":"tool_use","id":"t1","name":"Write","input":{"file_path":"/work/demo/src/a/b/X.java","content":"x\\ny\\n"}}],"usage":{"input_tokens":10,"output_tokens":5}}}
      {"type":"user","uuid":"u2","parentUuid":"a1","sessionId":"p1","timestamp":"2026-01-01T10:00:02Z","version":"2.0.1","message":{"role":"user","content":[{"type":"tool_result","tool_use_id":"t1","content":"ok"}]}}
      {"type":"assistant","uuid":"a2","parentUuid":"u2","sessionId":"p1","timestamp":"2026-01-01T10:00:03Z","version":"2.0.1","message":{"role":"assistant","id":"m2","model":"claude-test","content":[{"type":"tool_use","id":"t2","name":"Write","input":{"file_path":"/work/demo/src/a/Y.java","content":"y"}}],"usage":{"input_tokens":12,"output_tokens":7}}}
      {"type":"user","uuid":"u3","parentUuid":"a2","sessionId":"p1","timestamp":"2026-01-01T10:00:04Z","version":"2.0.1","message":{"role":"user","content":[{"type":"tool_result","tool_use_id":"t2","content":"ok"}]}}
      {"type":"assistant","uuid":"a3","parentUuid":"u3","sessionId":"p1","timestamp":"2026-01-01T10:00:05Z","version":"2.0.1","message":{"role":"assistant","id":"m3","model":"claude-test","content":[{"type":"tool_use","id":"t3","name":"Read","input":{"file_path":"/work/demo/src/a/b/X.java"}}],"usage":{"input_tokens":14,"output_tokens":2}}}
      {"type":"user","uuid":"u4","parentUuid":"a3","sessionId":"p1","timestamp":"2026-01-01T10:00:06Z","version":"2.0.1","message":{"role":"user","content":[{"type":"tool_result","tool_use_id":"t3","content":"x"}]}}
      {"type":"assistant","uuid":"a4","parentUuid":"u4","sessionId":"p1","timestamp":"2026-01-01T10:00:07Z","version":"2.0.1","message":{"role":"assistant","id":"m4","model":"claude-test","content":[{"type":"tool_use","id":"t4","name":"Read","input":{"file_path":"/etc/hosts"}}],"usage":{"input_tokens":16,"output_tokens":2}}}
      {"type":"user","uuid":"u5","parentUuid":"a4","sessionId":"p1","timestamp":"2026-01-01T10:00:08Z","version":"2.0.1","message":{"role":"user","content":[{"type":"tool_result","tool_use_id":"t4","content":"127.0.0.1 localhost"}]}}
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
        cwd -> "/work/demo",
        Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
  }

  private static void ingest(Database db, Session session) {
    new IngestWriter(db).ingest(session, ExtractorRegistry.load(), context(), List.of());
  }

  @Test
  void dirStatRollsUpFileEventsToEveryAncestor() throws Exception {
    try (Database db = Database.open(dir.resolve("home"))) {
      ingest(db, session());
      try (Connection c = db.dataSource().getConnection()) {
        // Writes of src/a/b/X.java and src/a/Y.java: two events, two distinct files below src/a.
        assertThat(stat(c, "src/a", "WRITTEN"))
            .containsEntry("events", 2L)
            .containsEntry("distinct_files", 2L)
            .containsEntry("sessions", 1L);
        // The read of X is counted on the directories above it, not on src/a's written counter.
        assertThat(stat(c, "src/a/b", "READ"))
            .containsEntry("events", 1L)
            .containsEntry("distinct_files", 1L);
        assertThat(stat(c, "src/a/b", "WRITTEN")).containsEntry("events", 1L);
        // The repo root equals the project total of the repo-relative paths: 3 of the 4 events.
        assertThat(stat(c, ".", "READ")).containsEntry("events", 1L);
        assertThat(stat(c, ".", "WRITTEN")).containsEntry("events", 2L);
        // The external file rolls up under its synthetic root, not under the repo root.
        assertThat(stat(c, "(external)", "READ")).containsEntry("events", 1L);
        assertThat(sumEvents(c)).isEqualTo(4L);
      }
    }
  }

  @Test
  void everyFileEventHasAPathAndClosureIncludesSelfAndParents() throws Exception {
    try (Database db = Database.open(dir.resolve("home"))) {
      ingest(db, session());
      try (Connection c = db.dataSource().getConnection()) {
        assertThat(count(c, "SELECT COUNT(*) FROM file_event WHERE path_id IS NULL")).isZero();
        // src/a/b/X.java has ancestors ., src, src/a, src/a/b and itself: 5 closure rows.
        assertThat(
                count(
                    c,
                    "SELECT COUNT(*) FROM path_closure pc JOIN path p"
                        + " ON p.id = pc.descendant_id WHERE p.rel_path = 'src/a/b/X.java'"))
            .isEqualTo(5);
        assertThat(
                count(
                    c,
                    "SELECT COUNT(*) FROM path WHERE rel_path = 'src'"
                        + " AND parent_id = (SELECT id FROM path WHERE rel_path = '.')"))
            .isEqualTo(1);
      }
    }
  }

  @Test
  void reIngestingTheSameSessionLeavesTheRollupUnchanged() throws Exception {
    try (Database db = Database.open(dir.resolve("home"))) {
      Session session = session();
      ingest(db, session);
      Map<String, Map<String, Object>> first;
      try (Connection c = db.dataSource().getConnection()) {
        first = snapshot(c);
      }
      ingest(db, session);
      try (Connection c = db.dataSource().getConnection()) {
        assertThat(snapshot(c)).isEqualTo(first);
        assertThat(sumEvents(c)).isEqualTo(4L);
        assertThat(count(c, "SELECT COUNT(*) FROM file_event")).isEqualTo(4);
      }
    }
  }

  @Test
  void fullRollupInSmallRangesGivesTheSameRows() throws Exception {
    try (Database db = Database.open(dir.resolve("home"))) {
      ingest(db, session());
      try (Connection c = db.dataSource().getConnection()) {
        PathStore.refreshAllDirStats(c, Long.MAX_VALUE);
        Map<String, Map<String, Object>> oneRange = snapshot(c);
        long totals =
            count(c, "SELECT SUM(path_id * 1000000 + files * 1000 + sessions) FROM dir_total");
        // Budget 1: every ancestor gets its own range. 6: several ancestors share one.
        for (long budget : new long[] {1, 6}) {
          PathStore.refreshAllDirStats(c, budget);
          assertThat(snapshot(c)).isEqualTo(oneRange);
          assertThat(
                  count(
                      c, "SELECT SUM(path_id * 1000000 + files * 1000 + sessions) FROM dir_total"))
              .isEqualTo(totals);
        }
        assertThat(sumEvents(c)).isEqualTo(4L);
      }
    }
  }

  /** The dir_stat row of a path and kind, keyed by the counter names. */
  private static Map<String, Object> stat(Connection c, String relPath, String kind)
      throws SQLException {
    try (PreparedStatement ps =
        c.prepareStatement(
            "SELECT ds.events, ds.distinct_files, ds.sessions, ds.lines FROM dir_stat ds"
                + " JOIN path p ON p.id = ds.path_id WHERE p.rel_path = ? AND ds.kind = ?")) {
      ps.setString(1, relPath);
      ps.setString(2, kind);
      try (ResultSet rs = ps.executeQuery()) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (rs.next()) {
          out.put("events", rs.getLong(1));
          out.put("distinct_files", rs.getLong(2));
          out.put("sessions", rs.getLong(3));
          out.put("lines", rs.getLong(4));
        }
        return out;
      }
    }
  }

  /** Every dir_stat row keyed by "path/kind". */
  private static Map<String, Map<String, Object>> snapshot(Connection c) throws SQLException {
    Map<String, Map<String, Object>> out = new LinkedHashMap<>();
    try (PreparedStatement ps =
            c.prepareStatement(
                "SELECT p.rel_path, ds.kind, ds.events, ds.distinct_files, ds.sessions, ds.lines"
                    + " FROM dir_stat ds JOIN path p ON p.id = ds.path_id"
                    + " ORDER BY p.rel_path, ds.kind");
        ResultSet rs = ps.executeQuery()) {
      while (rs.next()) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("events", rs.getLong(3));
        v.put("distinct_files", rs.getLong(4));
        v.put("sessions", rs.getLong(5));
        v.put("lines", rs.getLong(6));
        out.put(rs.getString(1) + "/" + rs.getString(2), v);
      }
    }
    return out;
  }

  /** The events of all root rows: repo root plus synthetic roots, which partition the paths. */
  private static long sumEvents(Connection c) throws SQLException {
    return count(
        c,
        "SELECT COALESCE(SUM(ds.events), 0) FROM dir_stat ds JOIN path p"
            + " ON p.id = ds.path_id WHERE p.parent_id IS NULL");
  }

  private static long count(Connection c, String sql) throws SQLException {
    try (PreparedStatement ps = c.prepareStatement(sql);
        ResultSet rs = ps.executeQuery()) {
      rs.next();
      return rs.getLong(1);
    }
  }
}
