package ccsa.store;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * V7 adds the indexes that E03 grid sorts use. Checks that they exist and that the plan of the
 * translator's sorted, paged query reads the index instead of sorting the table.
 */
class ToolCallSortIndexMigrationTest {

  @TempDir Path dir;

  @Test
  void sortIndexesExistAfterMigration() throws SQLException {
    String url = "jdbc:h2:file:" + dir.resolve("schema").toAbsolutePath();
    migrate(url, "7");

    List<String> indexes = new ArrayList<>();
    try (Connection c = DriverManager.getConnection(url, "sa", "");
        Statement st = c.createStatement();
        ResultSet rs =
            st.executeQuery(
                "SELECT INDEX_NAME FROM INFORMATION_SCHEMA.INDEXES"
                    + " WHERE TABLE_NAME = 'TOOL_CALL' AND INDEX_NAME LIKE 'TOOL_CALL_%'"
                    + " ORDER BY INDEX_NAME")) {
      while (rs.next()) {
        indexes.add(rs.getString(1));
      }
    }
    assertThat(indexes)
        .contains("TOOL_CALL_BYTES_IDX", "TOOL_CALL_LATENCY_IDX", "TOOL_CALL_TS_ID_IDX");
  }

  @Test
  void sortedPageReadsTheSortIndex() throws SQLException {
    String url = "jdbc:h2:file:" + dir.resolve("plan").toAbsolutePath();
    migrate(url, "7");
    try (Connection c = DriverManager.getConnection(url, "sa", "");
        Statement st = c.createStatement()) {
      st.execute("INSERT INTO session (session_id) VALUES ('s')");
      st.execute(
          "INSERT INTO tool_call (session_id, tool, status, latency_ms, result_bytes, ts)"
              + " SELECT 's', 'Bash', 'OK', MOD(X, 1000), MOD(X * 7, 1000),"
              + " DATEADD('SECOND', MOD(X * 13, 5000), TIMESTAMP '2026-06-01 00:00:00')"
              + " FROM SYSTEM_RANGE(1, 20000)");
      assertThat(planOf(st, "ts DESC NULLS LAST, id ASC NULLS LAST"))
          .contains("TOOL_CALL_TS_ID_IDX");
      assertThat(planOf(st, "latency_ms DESC NULLS LAST, id ASC NULLS LAST"))
          .contains("TOOL_CALL_LATENCY_IDX");
      assertThat(planOf(st, "result_bytes DESC NULLS LAST, id ASC NULLS LAST"))
          .contains("TOOL_CALL_BYTES_IDX");
    }
  }

  private static String planOf(Statement st, String orderBy) throws SQLException {
    StringBuilder plan = new StringBuilder();
    try (ResultSet rs =
        st.executeQuery(
            "EXPLAIN SELECT * FROM tool_call ORDER BY " + orderBy + " LIMIT 100 OFFSET 5000")) {
      while (rs.next()) {
        plan.append(rs.getString(1)).append('\n');
      }
    }
    return plan.toString();
  }

  private static void migrate(String url, String target) {
    Migrations.migrate(url, target);
  }
}
