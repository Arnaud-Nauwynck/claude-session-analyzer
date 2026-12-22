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
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** V6 fills {@code tool_call_sequence} for the calls that an older database already holds. */
class ToolCallSequenceMigrationTest {

  @TempDir Path dir;

  @Test
  void migrationFillsTheSequenceOfStoredCalls() throws SQLException {
    String url = "jdbc:h2:file:" + dir.resolve("old").toAbsolutePath();
    migrate(url, "5");
    try (Connection c = DriverManager.getConnection(url, "sa", "");
        Statement st = c.createStatement()) {
      st.execute("INSERT INTO session (session_id) VALUES ('s')");
      st.execute(
          "INSERT INTO assistant_turn (session_id, message_id, model, index, output_tokens)"
              + " VALUES ('s', 'm1', 'model-a', 0, 10)");
      st.execute(
          "INSERT INTO tool_call (id, session_id, agent_id, assistant_message_id, tool, status, ts)"
              + " VALUES (1, 's', NULL, 'm1', 'Bash', 'OK', TIMESTAMP '2026-01-01 00:00:02'),"
              + " (2, 's', NULL, 'm1', 'Bash', 'OK', TIMESTAMP '2026-01-01 00:00:01'),"
              + " (3, 's', 'sub', NULL, 'Bash', 'OK', TIMESTAMP '2026-01-01 00:00:03')");
    }

    migrate(url, "6");

    List<String> rows = new ArrayList<>();
    try (Connection c = DriverManager.getConnection(url, "sa", "");
        Statement st = c.createStatement();
        ResultSet rs =
            st.executeQuery(
                "SELECT tool_call_id, seq, token_share, model FROM tool_call_sequence"
                    + " ORDER BY 1")) {
      while (rs.next()) {
        rows.add(
            rs.getLong(1) + "|" + rs.getLong(2) + "|" + rs.getString(3) + "|" + rs.getString(4));
      }
    }
    assertThat(rows).containsExactly("1|2|5.0|model-a", "2|1|5.0|model-a", "3|1|null|null");
  }

  private static void migrate(String url, String target) {
    Flyway.configure()
        .dataSource(url, "sa", "")
        .locations("classpath:db/migration")
        .target(target)
        .load()
        .migrate();
  }
}
