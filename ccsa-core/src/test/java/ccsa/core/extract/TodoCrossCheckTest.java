package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;

class TodoCrossCheckTest {

  private static TaskEventRow todo(String agentId, String key, String status, boolean isFinal) {
    return new TaskEventRow(
        "s1",
        agentId,
        "e1",
        "t1",
        null,
        TaskEventRow.Source.TODO_WRITE,
        key,
        key,
        null,
        status,
        isFinal);
  }

  private static TodoFile file(String agentId, String content) {
    return new TodoFile("/cfg/todos/s1-agent-" + agentId + ".json", "s1", agentId, null, content);
  }

  @Test
  void flagsStatusDifferenceAndTodosMissingOnEitherSide() throws IOException {
    List<TaskEventRow> rows =
        List.of(
            todo("ag1", "a", "pending", false),
            todo("ag1", "a", "completed", true),
            todo("ag1", "b", "pending", true));
    String json =
        "[{\"content\":\"a\",\"status\":\"in_progress\"},"
            + "{\"content\":\"c\",\"status\":\"pending\"}]";

    List<TodoCrossCheck.Mismatch> mismatches =
        TodoCrossCheck.check(rows, List.of(file("ag1", json)));

    assertThat(mismatches)
        .containsExactly(
            new TodoCrossCheck.Mismatch("s1", "ag1", "a", "completed", "in_progress"),
            new TodoCrossCheck.Mismatch("s1", "ag1", "b", "pending", null),
            new TodoCrossCheck.Mismatch("s1", "ag1", "c", null, "pending"));
  }

  @Test
  void agreeingFileHasNoMismatch() throws IOException {
    List<TaskEventRow> rows = List.of(todo(null, "a", "completed", true));
    String json = "[{\"content\":\"  a \",\"status\":\"completed\",\"activeForm\":\"doing a\"}]";

    assertThat(TodoCrossCheck.check(rows, List.of(file(null, json)))).isEmpty();
  }

  @Test
  void rowsOfOtherAgentsAreNotCompared() throws IOException {
    List<TaskEventRow> rows = List.of(todo("other", "a", "completed", true));

    assertThat(TodoCrossCheck.check(rows, List.of(file("ag1", "[]")))).isEmpty();
  }

  @Test
  void emptyOrBlankFileCountsAsNoTodos() throws IOException {
    assertThat(TodoCrossCheck.parseTodos("")).isEmpty();
    assertThat(TodoCrossCheck.parseTodos("[]")).isEmpty();
  }

  @Test
  void nonArrayFileIsRejected() {
    assertThatThrownBy(() -> TodoCrossCheck.parseTodos("{\"todos\":[]}"))
        .isInstanceOf(IOException.class);
  }
}
