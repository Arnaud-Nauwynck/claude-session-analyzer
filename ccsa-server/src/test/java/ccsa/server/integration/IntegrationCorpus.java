package ccsa.server.integration;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Writes small synthetic Claude Code session files for the integration tests. */
final class IntegrationCorpus {

  private IntegrationCorpus() {}

  /** The session file of session {@code index} under {@code configDir/projects}. */
  static Path sessionFile(Path configDir, int index) {
    return configDir
        .resolve("projects")
        .resolve("-integration-proj-" + (index % 3))
        .resolve(sessionId(index) + ".jsonl");
  }

  static String sessionId(int index) {
    return String.format("sess-it-%04d", index);
  }

  /** Writes {@code count} sessions, each with one prompt and one tool call. */
  static void writeSessions(Path configDir, int count) throws IOException {
    for (int i = 0; i < count; i++) {
      Path file = sessionFile(configDir, i);
      Files.createDirectories(file.getParent());
      Files.writeString(file, sessionLines(i, 0), StandardCharsets.UTF_8);
    }
  }

  /** Appends one more prompt and tool call to session {@code index}. */
  static void appendTurn(Path configDir, int index, int turn) throws IOException {
    Files.writeString(
        sessionFile(configDir, index),
        sessionLines(index, turn),
        StandardCharsets.UTF_8,
        StandardOpenOption.APPEND);
  }

  private static String sessionLines(int index, int turn) {
    String sid = sessionId(index);
    String ts = String.format("2026-12-20T10:%02d:00Z", (index + turn) % 60);
    return "{\"type\":\"user\",\"uuid\":\""
        + sid
        + "-u"
        + turn
        + "\",\"sessionId\":\""
        + sid
        + "\",\"timestamp\":\""
        + ts
        + "\",\"message\":{\"role\":\"user\",\"content\":\"prompt "
        + turn
        + " of "
        + sid
        + "\"}}\n"
        + "{\"type\":\"assistant\",\"uuid\":\""
        + sid
        + "-a"
        + turn
        + "\",\"sessionId\":\""
        + sid
        + "\",\"timestamp\":\""
        + ts
        + "\",\"message\":{\"id\":\"msg-"
        + sid
        + "-"
        + turn
        + "\",\"role\":\"assistant\",\"model\":\"claude-test\",\"content\":[{\"type\":\"tool_use\","
        + "\"id\":\"toolu-"
        + sid
        + "-"
        + turn
        + "\",\"name\":\"Bash\",\"input\":{\"command\":\"ls "
        + turn
        + "\"}}],\"usage\":{\"input_tokens\":3,\"output_tokens\":5}}}\n";
  }
}
