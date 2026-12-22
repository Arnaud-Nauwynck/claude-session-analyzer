package ccsa.store;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.pattern.MatchMode;
import ccsa.core.pattern.PatternCompiler;
import ccsa.core.pattern.PatternDef;
import ccsa.core.pattern.PatternSet;
import ccsa.core.pattern.ResultFilter;
import ccsa.core.pattern.Syntax;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** E17 target: 1M stored tool calls re-matched in at most 10 s. Run with -Dccsa.excludedGroups= */
@Tag("slow")
class PatternRematchBenchmarkTest {

  private static final int CALLS = 1_000_000;

  @TempDir Path dir;

  private static PatternDef def(String name, String tool, String glob, int priority) {
    return new PatternDef(
        name, null, tool, Syntax.GLOB, glob, null, ResultFilter.ANY, priority, true, 1);
  }

  private static long count(Database db, String sql) throws Exception {
    try (Connection c = db.dataSource().getConnection();
        Statement st = c.createStatement();
        ResultSet rs = st.executeQuery(sql)) {
      rs.next();
      return rs.getLong(1);
    }
  }

  @Test
  void rematchesOneMillionCallsWithinTenSeconds() throws Exception {
    PatternDef bash = def("all-bash", "Bash", "*", 0);
    PatternDef read = def("all-read", "Read", "*", 0);
    PatternDef mvn = def("maven", "Bash", "mvn *", 5);
    PatternSet before = PatternCompiler.compile(List.of(bash, read), MatchMode.FIRST);
    PatternSet after = PatternCompiler.compile(List.of(bash, read, mvn), MatchMode.FIRST);

    try (Database db = Database.open(dir.resolve("bench"))) {
      // Half Bash, half Read; one Bash call in five is a maven one. All start classified.
      db.write(
          () -> {
            try (Connection c = db.dataSource().getConnection();
                Statement st = c.createStatement()) {
              st.execute("INSERT INTO project (encoded_dir) VALUES ('bench')");
              st.execute(
                  "INSERT INTO session (session_id, project_id) SELECT 's', id FROM project");
              st.execute(
                  "INSERT INTO tool_call (tool_use_id, session_id, tool, input, status,"
                      + " latency_ms, result_bytes, ts) SELECT 't' || X, 's',"
                      + " CASE WHEN MOD(X, 2) = 0 THEN 'Bash' ELSE 'Read' END,"
                      + " CAST(CASE"
                      + " WHEN MOD(X, 10) = 0 THEN JSON_OBJECT('command': 'mvn test ' || X)"
                      + " WHEN MOD(X, 2) = 0 THEN JSON_OBJECT('command': 'ls -l src/' || X)"
                      + " ELSE JSON_OBJECT('file_path': '/work/demo/F' || X) END AS JSON),"
                      + " 'OK', MOD(X, 997), MOD(X, 4099),"
                      + " DATEADD('SECOND', X, TIMESTAMP WITH TIME ZONE '2026-01-01 00:00:00Z')"
                      + " FROM SYSTEM_RANGE(1, "
                      + CALLS
                      + ")");
            }
            return null;
          });
      PatternStore.rematch(db, before, "all-bash");
      PatternStore.rematch(db, before, "all-read");

      long start = System.nanoTime();
      PatternStore.RematchStats stats = PatternStore.rematch(db, after, "maven");
      long millis = (System.nanoTime() - start) / 1_000_000;
      System.out.println("re-match of " + CALLS + " calls: " + millis + " ms");

      assertThat(stats.callsScanned()).isEqualTo(CALLS);
      assertThat(stats.callsChanged()).isEqualTo(CALLS / 10);
      assertThat(
              count(
                  db,
                  "SELECT COUNT(*) FROM tool_call_match m JOIN pattern p ON p.id = m.pattern_id"
                      + " WHERE p.name = 'maven'"))
          .isEqualTo(CALLS / 10);
      assertThat(millis).isLessThanOrEqualTo(10_000);
    }
  }
}
