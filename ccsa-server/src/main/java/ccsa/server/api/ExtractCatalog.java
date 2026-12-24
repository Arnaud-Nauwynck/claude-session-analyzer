package ccsa.server.api;

import ccsa.core.extract.AssistantTurnRow;
import ccsa.core.extract.BashCallRow;
import ccsa.core.extract.BashSideEffectRow;
import ccsa.core.extract.CompactionRow;
import ccsa.core.extract.ErrorEventRow;
import ccsa.core.extract.FileEventRow;
import ccsa.core.extract.PlanRow;
import ccsa.core.extract.PromptRow;
import ccsa.core.extract.SessionSummaryRow;
import ccsa.core.extract.SubagentRow;
import ccsa.core.extract.TaskEventRow;
import ccsa.core.extract.ToolCallRow;
import ccsa.core.schema.ColumnDef;
import ccsa.core.schema.ColumnKind;
import ccsa.core.schema.FilterType;
import java.util.List;
import java.util.Optional;

/**
 * The extracts the REST API serves from the store, each with its row record and table.
 *
 * <p>E04 (modified files) and E05 (file reads) are folded from {@code file_event} and have no table
 * of their own, so they are not listed here.
 */
public final class ExtractCatalog {

  /**
   * One served extract.
   *
   * @param id the extract id, such as {@code E03}
   * @param title a short human-readable name
   * @param rowType the row record; its components define the columns
   * @param table the SQL table holding the rows
   * @param keys the SQL names of the unique key, used as the final sort tie-break
   * @param derived columns computed by the query, served after the row record's columns
   */
  public record Entry(
      String id,
      String title,
      Class<? extends Record> rowType,
      String table,
      List<String> keys,
      List<Derived> derived) {

    Entry(
        String id, String title, Class<? extends Record> rowType, String table, List<String> keys) {
      this(id, title, rowType, table, keys, List.of());
    }
  }

  /**
   * A column that is not stored with the row.
   *
   * @param column its definition, as {@code /schema} serves it
   * @param sql the SQL expression, fixed here; it may refer to the columns of the entry's table
   */
  public record Derived(ColumnDef column, String sql) {}

  /** What the Sessions screen shows beside the E01 summary: counts over E18 and E07 rows. */
  private static final List<Derived> SESSION_COUNTS =
      List.of(
          count(
              "filesChanged",
              "files_changed",
              "Distinct files written or deleted, subagents included",
              "(SELECT COUNT(DISTINCT f.abs_path) FROM file_event f"
                  + " WHERE f.session_id = session.session_id"
                  + " AND f.kind IN ('WRITTEN', 'DELETED'))"),
          count(
              "errors",
              "errors",
              "Errors and interruptions (E07), subagents included",
              "(SELECT COUNT(*) FROM error_event e WHERE e.session_id = session.session_id)"));

  /** The archived content of the matched plan file, which outlives the file itself. */
  private static final List<Derived> PLAN_FILE_CONTENT =
      List.of(
          new Derived(
              new ColumnDef(
                  "planFileContent",
                  "plan_file_content",
                  "java.lang.String",
                  ColumnKind.TEXT,
                  FilterType.NONE,
                  List.of(),
                  false,
                  List.of(),
                  false,
                  true,
                  "Content of the matched plan file, as archived when the session was indexed",
                  false,
                  false),
              "(SELECT a.content FROM plan_file_archive a"
                  + " WHERE a.session_id = plan.session_id AND a.tool_use_id = plan.tool_use_id)"));

  private static final List<Entry> ENTRIES =
      List.of(
          new Entry(
              "E01",
              "Session summary",
              SessionSummaryRow.class,
              "session",
              List.of("session_id"),
              SESSION_COUNTS),
          new Entry(
              "E02", "Assistant turns", AssistantTurnRow.class, "assistant_turn", List.of("id")),
          new Entry("E03", "Tool calls", ToolCallRow.class, "tool_call", List.of("id")),
          new Entry("E06", "Bash commands", BashCallRow.class, "bash_cmd", List.of("id")),
          new Entry(
              "E07", "Errors and interruptions", ErrorEventRow.class, "error_event", List.of("id")),
          new Entry("E08", "User prompts", PromptRow.class, "prompt", List.of("id")),
          new Entry("E09", "Task timeline", TaskEventRow.class, "task_event", List.of("id")),
          // Inserted in tree order, so the default sort by id keeps it.
          new Entry("E10", "Subagent tree", SubagentRow.class, "agent", List.of("id")),
          new Entry("E11", "Plans", PlanRow.class, "plan", List.of("id"), PLAN_FILE_CONTENT),
          new Entry("E12", "Compaction events", CompactionRow.class, "compaction", List.of("id")),
          new Entry(
              "E15",
              "Bash side-effect files",
              BashSideEffectRow.class,
              "bash_side_effect",
              List.of("id")),
          new Entry("E18", "File events", FileEventRow.class, "file_event", List.of("id")));

  private ExtractCatalog() {}

  private static Derived count(String name, String sqlName, String description, String sql) {
    ColumnDef column =
        new ColumnDef(
            name,
            sqlName,
            "long",
            ColumnKind.LONG,
            FilterType.NUMBER,
            List.of(),
            false,
            List.of(),
            true,
            false,
            description,
            false,
            false);
    return new Derived(column, sql);
  }

  /** All served extracts, sorted by id. */
  public static List<Entry> all() {
    return ENTRIES;
  }

  /** The served extract with the given id, if any. */
  public static Optional<Entry> find(String id) {
    return ENTRIES.stream().filter(e -> e.id().equals(id)).findFirst();
  }
}
