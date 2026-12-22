package ccsa.core.extract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;

/**
 * E09 cross-check: compares the final todo state the transcript reaches (the last {@code TodoWrite}
 * status of each todo, from {@link TaskTimelineExtractor}) with the latest snapshot in the {@code
 * todos/} file of the same agent. A todo is compared by its normalized content, the same key the
 * extractor uses.
 */
public final class TodoCrossCheck {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private TodoCrossCheck() {}

  /**
   * A todo whose final status differs between the transcript and the {@code todos/} file.
   *
   * @param sessionId the session id
   * @param agentId the subagent id, or null for the main agent
   * @param taskKey the normalized todo content
   * @param transcriptStatus the final status in the transcript, or null when the transcript never
   *     mentions the todo
   * @param fileStatus the status in the {@code todos/} file, or null when the file lacks the todo
   */
  public record Mismatch(
      String sessionId,
      String agentId,
      String taskKey,
      String transcriptStatus,
      String fileStatus) {}

  /**
   * The mismatches between {@code rows} (the E09 rows of a session) and {@code files}, ordered by
   * file path, then todo content.
   *
   * @throws IOException when a file is not a JSON array of todos
   */
  public static List<Mismatch> check(List<TaskEventRow> rows, List<TodoFile> files)
      throws IOException {
    List<Mismatch> out = new ArrayList<>();
    List<TodoFile> sorted = new ArrayList<>(files);
    sorted.sort(Comparator.comparing(TodoFile::path));
    for (TodoFile f : sorted) {
      Map<String, String> fileStatus = parseTodos(f.content());
      Map<String, String> transcript = finalTodoStatus(rows, f.sessionId(), f.agentId());
      TreeSet<String> keys = new TreeSet<>(fileStatus.keySet());
      keys.addAll(transcript.keySet());
      for (String key : keys) {
        String t = transcript.get(key);
        String fs = fileStatus.get(key);
        if (!Objects.equals(t, fs)) {
          out.add(new Mismatch(f.sessionId(), f.agentId(), key, t, fs));
        }
      }
    }
    return out;
  }

  /** The final status of each TodoWrite todo of one agent of a session. */
  static Map<String, String> finalTodoStatus(
      List<TaskEventRow> rows, String sessionId, String agentId) {
    Map<String, String> out = new LinkedHashMap<>();
    for (TaskEventRow r : rows) {
      if (r.source() == TaskEventRow.Source.TODO_WRITE
          && r.isFinal()
          && r.sessionId().equals(sessionId)
          && Objects.equals(r.agentId(), agentId)) {
        out.put(r.taskKey(), r.status());
      }
    }
    return out;
  }

  /** The todo statuses of a {@code todos/} file, keyed by normalized content. */
  static Map<String, String> parseTodos(String json) throws IOException {
    JsonNode root = MAPPER.readTree(json == null || json.isBlank() ? "[]" : json);
    if (!root.isArray()) {
      throw new IOException("todos file is not a JSON array");
    }
    Map<String, String> out = new LinkedHashMap<>();
    for (JsonNode t : root) {
      String key = TaskTimelineExtractor.normalize(t.path("content").asText(null));
      String status = t.path("status").asText(null);
      if (key != null && status != null) {
        out.put(key, status);
      }
    }
    return out;
  }
}
