package ccsa.core.extract;

import ccsa.core.context.ExtractContext;
import ccsa.core.session.Session;
import ccsa.core.session.ToolCall;
import ccsa.core.session.ToolCalls;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * E09: one {@link TaskEventRow} per status change of a task, from three tools.
 *
 * <ul>
 *   <li>{@code TodoWrite}: each call sends the full todo list. A todo is keyed by its normalized
 *       content, and a row is emitted for each todo whose status differs from the previous snapshot
 *       of the same agent.
 *   <li>{@code TaskCreate}: starts a task as {@code pending}. The key is the id in the result
 *       ({@code #n}) when present, else the number of the create call within the agent, which is
 *       how Claude Code numbers tasks.
 *   <li>{@code TaskUpdate}: keyed by its {@code taskId}; a row when its {@code status} changes.
 * </ul>
 *
 * <p>Only calls that succeeded are applied; an errored or interrupted call changed nothing. The
 * {@code todos/} file cross-check is not part of this extractor: the extractor sees only the
 * session, not the directory it came from.
 */
public final class TaskTimelineExtractor implements Extractor<TaskEventRow> {

  public static final String ID = "E09";

  private static final Pattern TASK_ID_IN_RESULT = Pattern.compile("#(\\d+)");

  /** Status a task has right after TaskCreate. */
  static final String CREATED_STATUS = "pending";

  @Override
  public String id() {
    return ID;
  }

  @Override
  public Class<TaskEventRow> rowType() {
    return TaskEventRow.class;
  }

  /** Per-agent state carried across calls. */
  private static final class State {
    /** TodoWrite: normalized content to status, from the last snapshot. */
    Map<String, String> todos = new LinkedHashMap<>();

    /** TaskCreate/TaskUpdate: task key to current status. */
    Map<String, String> tasks = new HashMap<>();

    /** TaskCreate/TaskUpdate: task key to subject. */
    Map<String, String> titles = new HashMap<>();

    /** Number of TaskCreate calls so far. */
    int created;
  }

  @Override
  public Stream<TaskEventRow> extract(Session s, ExtractContext ctx) {
    List<ToolCall> calls = ToolCalls.pair(s);
    Map<String, State> states = new HashMap<>();
    List<TaskEventRow> out = new ArrayList<>();
    for (ToolCall c : calls) {
      if (c.name() == null || c.input() == null || c.status() != ToolCall.Status.OK) {
        continue;
      }
      if (c.entryUuid() == null) {
        continue;
      }
      State st = states.computeIfAbsent(Objects.toString(c.agentId(), ""), k -> new State());
      switch (c.name()) {
        case "TodoWrite" -> todoWrite(s, c, st, out);
        case "TaskCreate" -> taskCreate(s, c, st, out);
        case "TaskUpdate" -> taskUpdate(s, c, st, out);
        default -> {
          // not a task tool
        }
      }
    }
    return markFinal(out).stream();
  }

  private static void todoWrite(Session s, ToolCall c, State st, List<TaskEventRow> out) {
    JsonNode todos = c.input().path("todos");
    if (!todos.isArray()) {
      return;
    }
    Map<String, String> next = new LinkedHashMap<>();
    for (JsonNode t : todos) {
      String key = normalize(t.path("content").asText(null));
      String status = t.path("status").asText(null);
      if (key != null && status != null) {
        next.put(key, status);
      }
    }
    for (Map.Entry<String, String[]> e : todoTransitions(st.todos, next).entrySet()) {
      String[] fromTo = e.getValue();
      out.add(
          row(s, c, TaskEventRow.Source.TODO_WRITE, e.getKey(), e.getKey(), fromTo[0], fromTo[1]));
    }
    st.todos = next;
  }

  private static void taskCreate(Session s, ToolCall c, State st, List<TaskEventRow> out) {
    String subject = normalize(c.input().path("subject").asText(null));
    if (subject == null) {
      return;
    }
    st.created++;
    String key = taskIdFromResult(c);
    if (key == null) {
      key = Integer.toString(st.created);
    }
    st.tasks.put(key, CREATED_STATUS);
    st.titles.put(key, subject);
    out.add(row(s, c, TaskEventRow.Source.TASK_CREATE, key, subject, null, CREATED_STATUS));
  }

  private static void taskUpdate(Session s, ToolCall c, State st, List<TaskEventRow> out) {
    String taskId = c.input().path("taskId").asText(null);
    String status = c.input().path("status").asText(null);
    if (taskId == null || taskId.isBlank() || status == null) {
      return;
    }
    String from = st.tasks.get(taskId);
    if (status.equals(from)) {
      return;
    }
    st.tasks.put(taskId, status);
    out.add(
        row(s, c, TaskEventRow.Source.TASK_UPDATE, taskId, st.titles.get(taskId), from, status));
  }

  /** The task number in a TaskCreate result such as {@code Task #3 created}, or null. */
  static String taskIdFromResult(ToolCall c) {
    if (c.result() == null) {
      return null;
    }
    String text = ToolCallExtractor.payloadText(c.result().content());
    Matcher m = TASK_ID_IN_RESULT.matcher(text == null ? "" : text);
    return m.find() ? m.group(1) : null;
  }

  /** Content on one line with surrounding and repeated whitespace removed; null when empty. */
  static String normalize(String content) {
    if (content == null) {
      return null;
    }
    String line = content.replaceAll("\\s+", " ").strip();
    return line.isEmpty() ? null : line;
  }

  private static TaskEventRow row(
      Session s,
      ToolCall c,
      TaskEventRow.Source source,
      String key,
      String title,
      String from,
      String to) {
    return new TaskEventRow(
        s.id(),
        c.agentId(),
        c.entryUuid(),
        c.toolUseId(),
        c.timestamp(),
        source,
        key,
        title,
        from,
        to,
        false);
  }

  /** Marks the last row of each task, per agent, tool family and key. */
  private static List<TaskEventRow> markFinal(List<TaskEventRow> rows) {
    Map<String, Integer> last = new HashMap<>();
    for (int i = 0; i < rows.size(); i++) {
      last.put(identity(rows.get(i)), i);
    }
    List<TaskEventRow> out = new ArrayList<>(rows.size());
    for (int i = 0; i < rows.size(); i++) {
      TaskEventRow r = rows.get(i);
      boolean isFinal = last.get(identity(r)) == i;
      out.add(
          isFinal
              ? new TaskEventRow(
                  r.sessionId(),
                  r.agentId(),
                  r.entryUuid(),
                  r.toolUseId(),
                  r.ts(),
                  r.source(),
                  r.taskKey(),
                  r.title(),
                  r.fromStatus(),
                  r.status(),
                  true)
              : r);
    }
    return out;
  }

  private static String identity(TaskEventRow r) {
    String family = r.source() == TaskEventRow.Source.TODO_WRITE ? "todo" : "task";
    return Objects.toString(r.agentId(), "") + "\u0000" + family + "\u0000" + r.taskKey();
  }

  /** The status transitions between two TodoWrite snapshots, as {@code key -> [from, to]}. */
  static Map<String, String[]> todoTransitions(Map<String, String> prev, Map<String, String> next) {
    Map<String, String[]> out = new LinkedHashMap<>();
    for (Map.Entry<String, String> e : next.entrySet()) {
      String from = prev.get(e.getKey());
      if (!e.getValue().equals(from)) {
        out.put(e.getKey(), new String[] {from, e.getValue()});
      }
    }
    return out;
  }
}
