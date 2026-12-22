package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.session.Session;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TaskTimelineExtractorTest {

  private static List<TaskEventRow> rows(String fixture) throws IOException {
    TaskTimelineExtractor extractor = new TaskTimelineExtractor();
    List<TaskEventRow> out = new ArrayList<>();
    for (Session s : GoldenHarness.sessions(fixture, null)) {
      extractor.extract(s, GoldenHarness.CTX).forEach(out::add);
    }
    return out;
  }

  /**
   * Hand-checked against the raw JSONL of syn-tools-extended: TaskCreate "Phase 0" (no id in the
   * result, so key 1), TaskUpdate taskId 1 to completed; one TodoWrite with a pending todo.
   */
  @Test
  void syntheticFixtureTaskTransitions() throws IOException {
    List<TaskEventRow> rows = rows("syn-tools-extended");
    List<TaskEventRow> tasks =
        rows.stream().filter(r -> r.source() != TaskEventRow.Source.TODO_WRITE).toList();
    assertThat(tasks)
        .extracting(
            TaskEventRow::source,
            TaskEventRow::taskKey,
            TaskEventRow::title,
            TaskEventRow::fromStatus,
            TaskEventRow::status,
            TaskEventRow::isFinal)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple(
                TaskEventRow.Source.TASK_CREATE, "1", "Phase 0", null, "pending", false),
            org.assertj.core.groups.Tuple.tuple(
                TaskEventRow.Source.TASK_UPDATE, "1", "Phase 0", "pending", "completed", true));
  }

  @Test
  void todoTransitionsOnlyReportChanges() {
    Map<String, String> prev = Map.of("a", "pending", "b", "in_progress");
    Map<String, String> next = Map.of("a", "completed", "b", "in_progress", "c", "pending");
    assertThat(TaskTimelineExtractor.todoTransitions(prev, next))
        .containsOnlyKeys("a", "c")
        .satisfies(
            m -> {
              assertThat(m.get("a")).containsExactly("pending", "completed");
              assertThat(m.get("c")).containsExactly(null, "pending");
            });
  }

  @Test
  void normalizeCollapsesWhitespaceAndRejectsEmpty() {
    assertThat(TaskTimelineExtractor.normalize("  write   tests\n now "))
        .isEqualTo("write tests now");
    assertThat(TaskTimelineExtractor.normalize(" \t ")).isNull();
    assertThat(TaskTimelineExtractor.normalize(null)).isNull();
  }
}
