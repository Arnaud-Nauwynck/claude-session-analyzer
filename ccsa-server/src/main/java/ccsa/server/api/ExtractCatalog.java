package ccsa.server.api;

import ccsa.core.extract.AssistantTurnRow;
import ccsa.core.extract.BashCallRow;
import ccsa.core.extract.ErrorEventRow;
import ccsa.core.extract.FileEventRow;
import ccsa.core.extract.PromptRow;
import ccsa.core.extract.SessionSummaryRow;
import ccsa.core.extract.TaskEventRow;
import ccsa.core.extract.ToolCallRow;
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
   */
  public record Entry(
      String id, String title, Class<? extends Record> rowType, String table, List<String> keys) {}

  private static final List<Entry> ENTRIES =
      List.of(
          new Entry(
              "E01", "Session summary", SessionSummaryRow.class, "session", List.of("session_id")),
          new Entry(
              "E02", "Assistant turns", AssistantTurnRow.class, "assistant_turn", List.of("id")),
          new Entry("E03", "Tool calls", ToolCallRow.class, "tool_call", List.of("id")),
          new Entry("E06", "Bash commands", BashCallRow.class, "bash_cmd", List.of("id")),
          new Entry(
              "E07", "Errors and interruptions", ErrorEventRow.class, "error_event", List.of("id")),
          new Entry("E08", "User prompts", PromptRow.class, "prompt", List.of("id")),
          new Entry("E09", "Task timeline", TaskEventRow.class, "task_event", List.of("id")),
          new Entry("E18", "File events", FileEventRow.class, "file_event", List.of("id")));

  private ExtractCatalog() {}

  /** All served extracts, sorted by id. */
  public static List<Entry> all() {
    return ENTRIES;
  }

  /** The served extract with the given id, if any. */
  public static Optional<Entry> find(String id) {
    return ENTRIES.stream().filter(e -> e.id().equals(id)).findFirst();
  }
}
