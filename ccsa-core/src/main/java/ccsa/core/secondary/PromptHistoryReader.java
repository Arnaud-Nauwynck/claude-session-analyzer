package ccsa.core.secondary;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.function.UnaryOperator;

/** The prompt history across projects: {@code history.jsonl}. */
public final class PromptHistoryReader {

  private static final ObjectMapper JSON = new ObjectMapper();

  /** One prompt typed by the user; all but the text may be null. */
  public record Prompt(Instant ts, String project, String sessionId, String text) {}

  private PromptHistoryReader() {}

  /**
   * The newest prompts that match, newest first (the reverse of file order). Lines that are not a
   * prompt are skipped.
   *
   * @param project keeps the prompts of this working directory only; null means all
   * @param query keeps the prompts containing it, ignoring case; null means all
   * @param mask applied to each text before it is matched, so that a search cannot probe a secret
   */
  public static List<Prompt> read(
      Path configDir, String project, String query, int limit, UnaryOperator<String> mask)
      throws IOException {
    Path file = configDir.resolve("history.jsonl");
    if (limit < 1 || !Files.isRegularFile(file)) {
      return List.of();
    }
    String needle = query == null ? null : query.toLowerCase(Locale.ROOT);
    Deque<Prompt> newest = new ArrayDeque<>();
    // Not Files.newBufferedReader: a broken byte must not fail the whole file.
    try (BufferedReader in =
        new BufferedReader(
            new InputStreamReader(Files.newInputStream(file), StandardCharsets.UTF_8))) {
      for (String line = in.readLine(); line != null; line = in.readLine()) {
        JsonNode node;
        try {
          node = JSON.readTree(line);
        } catch (JsonProcessingException e) {
          continue;
        }
        if (node == null || !node.path("display").isTextual()) {
          continue;
        }
        String dir = node.path("project").asText(null);
        if (project != null && !project.equals(dir)) {
          continue;
        }
        String text = mask.apply(node.path("display").asText());
        if (needle != null && !text.toLowerCase(Locale.ROOT).contains(needle)) {
          continue;
        }
        JsonNode ts = node.path("timestamp");
        newest.addFirst(
            new Prompt(
                ts.isNumber() ? Instant.ofEpochMilli(ts.asLong()) : null,
                dir,
                node.path("sessionId").asText(null),
                text));
        if (newest.size() > limit) {
          newest.removeLast();
        }
      }
    }
    return new ArrayList<>(newest);
  }
}
