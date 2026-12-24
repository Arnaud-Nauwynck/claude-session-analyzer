package ccsa.store;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.extract.AssistantTextRow;
import ccsa.core.extract.AssistantTurnRow;
import ccsa.core.extract.BashCallRow;
import ccsa.core.extract.ErrorEventRow;
import ccsa.core.extract.FileEventRow;
import ccsa.core.extract.PlanRow;
import ccsa.core.extract.PromptRow;
import ccsa.core.extract.SessionSummaryRow;
import ccsa.core.extract.SubagentRow;
import ccsa.core.extract.TaskEventRow;
import ccsa.core.extract.ToolCallRow;
import ccsa.core.schema.ColumnDef;
import ccsa.core.schema.RowSchema;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Checks that the Flyway schema matches the extract row records: every RowSchema column of an
 * extract has a column of the same snake_case name in its table. Runs the migrations on a temp H2
 * file, as {@code mvn verify} does.
 */
class SchemaConsistencyTest {

  /** Extract row type to the table that stores its rows. */
  static final Map<Class<? extends Record>, String> TABLE_OF_ROW = tableOfRow();

  private static Map<Class<? extends Record>, String> tableOfRow() {
    Map<Class<? extends Record>, String> m = new LinkedHashMap<>();
    m.put(SessionSummaryRow.class, "session");
    m.put(AssistantTurnRow.class, "assistant_turn");
    m.put(ToolCallRow.class, "tool_call");
    m.put(BashCallRow.class, "bash_cmd");
    m.put(PromptRow.class, "prompt");
    m.put(ErrorEventRow.class, "error_event");
    m.put(SubagentRow.class, "agent");
    m.put(FileEventRow.class, "file_event");
    m.put(TaskEventRow.class, "task_event");
    m.put(PlanRow.class, "plan");
    m.put(ccsa.core.extract.CompactionRow.class, "compaction");
    m.put(AssistantTextRow.class, "assistant_text");
    return m;
  }

  @TempDir Path dir;

  @Test
  void migrationsCreateEveryExtractTable() throws SQLException {
    String url = migrate(dir.resolve("schema-check"));
    try (Connection c = DriverManager.getConnection(url, "sa", "")) {
      for (Map.Entry<Class<? extends Record>, String> e : TABLE_OF_ROW.entrySet()) {
        Set<String> tableColumns = columnsOf(c, e.getValue());
        assertThat(tableColumns).as("table %s exists", e.getValue()).isNotEmpty();
        Set<String> missing = new HashSet<>();
        for (ColumnDef col : RowSchema.of(e.getKey()).columns()) {
          if (!tableColumns.contains(col.sqlName().toUpperCase())) {
            missing.add(col.sqlName());
          }
        }
        assertThat(missing)
            .as("columns of %s missing from table %s", e.getKey().getSimpleName(), e.getValue())
            .isEmpty();
      }
    }
  }

  private static String migrate(Path base) {
    String url = "jdbc:h2:file:" + base.toAbsolutePath();
    Migrations.migrate(url);
    return url;
  }

  private static Set<String> columnsOf(Connection c, String table) throws SQLException {
    Set<String> cols = new HashSet<>();
    try (PreparedStatement ps =
        c.prepareStatement(
            "SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS"
                + " WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_NAME = ?")) {
      ps.setString(1, table.toUpperCase());
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          // Quoted identifiers keep their case (the "end" column), so compare in upper case.
          cols.add(rs.getString(1).toUpperCase());
        }
      }
    }
    return cols;
  }
}
