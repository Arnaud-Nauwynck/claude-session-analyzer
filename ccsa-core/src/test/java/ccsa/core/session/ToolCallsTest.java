package ccsa.core.session;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.model.TokenUsage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ToolCallsTest {

  private static final String SESSION = "aaaaaaaa-0000-4000-8000-000000000001";
  private static final String USAGE =
      "\"usage\":{\"input_tokens\":10,\"output_tokens\":5,"
          + "\"cache_read_input_tokens\":100,\"cache_creation_input_tokens\":20}";

  @TempDir Path dir;

  /** Writes a synthetic session: 3 lines of message m1, an interruption, an orphan result. */
  private Session session() throws IOException {
    String[] lines = {
      line(
          "u1",
          null,
          "user",
          "2026-01-01T10:00:00Z",
          "\"message\":{\"role\":\"user\",\"content\":\"hi\"}"),
      line(
          "a1",
          "u1",
          "assistant",
          "2026-01-01T10:00:01Z",
          assistant("m1", "[{\"type\":\"text\",\"text\":\"ok\"}]")),
      line(
          "a2",
          "a1",
          "assistant",
          "2026-01-01T10:00:02Z",
          assistant(
              "m1",
              "[{\"type\":\"tool_use\",\"id\":\"t1\",\"name\":\"Bash\",\"input\":{\"command\":\"ls\"}}]")),
      line(
          "a3",
          "a2",
          "assistant",
          "2026-01-01T10:00:02Z",
          assistant(
              "m1",
              "[{\"type\":\"tool_use\",\"id\":\"t2\",\"name\":\"Read\",\"input\":{\"file_path\":\"x\"}}]")),
      line("u2", "a3", "user", "2026-01-01T10:00:03Z", result("t1", "\"out\"", false)),
      line("u3", "u2", "user", "2026-01-01T10:00:05Z", result("t2", "\"boom\"", true)),
      line(
          "a4",
          "u3",
          "assistant",
          "2026-01-01T10:00:06Z",
          assistant(
              "m2", "[{\"type\":\"tool_use\",\"id\":\"t3\",\"name\":\"Bash\",\"input\":{}}]")),
      line(
          "u4",
          "a4",
          "user",
          "2026-01-01T10:00:07Z",
          "\"message\":{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"[Request interrupted by user]\"}]}"),
      line(
          "a5",
          "u4",
          "assistant",
          "2026-01-01T10:00:08Z",
          assistant(
              "m3", "[{\"type\":\"tool_use\",\"id\":\"t4\",\"name\":\"Grep\",\"input\":{}}]")),
      line("u5", "a5", "user", "2026-01-01T10:00:09Z", result("zz", "\"stray\"", false)),
      // the late result of t3, interrupted at u4, arrives after the interruption
      line("u6", "u5", "user", "2026-01-01T10:00:10Z", result("t3", "\"late\"", false)),
    };
    Path file = dir.resolve(SESSION + ".jsonl");
    Files.writeString(file, String.join("\n", lines) + "\n");
    return SessionAssembler.assemble(SESSION, List.of(SourceFile.read(file)));
  }

  private static String line(String uuid, String parent, String type, String ts, String rest) {
    String parentJson = parent == null ? "null" : "\"" + parent + "\"";
    return "{\"type\":\""
        + type
        + "\",\"uuid\":\""
        + uuid
        + "\",\"parentUuid\":"
        + parentJson
        + ",\"sessionId\":\""
        + SESSION
        + "\",\"timestamp\":\""
        + ts
        + "\",\"isSidechain\":false,"
        + (rest.startsWith("\"message\"") ? rest : "\"message\":" + rest)
        + "}";
  }

  private static String assistant(String messageId, String content) {
    return "{\"id\":\""
        + messageId
        + "\",\"role\":\"assistant\",\"model\":\"claude-test\","
        + USAGE
        + ",\"content\":"
        + content
        + "}";
  }

  private static String result(String toolUseId, String content, boolean isError) {
    return "{\"role\":\"user\",\"content\":[{\"type\":\"tool_result\",\"tool_use_id\":\""
        + toolUseId
        + "\",\"content\":"
        + content
        + ",\"is_error\":"
        + isError
        + "}]}";
  }

  @Test
  void pairsResultsWithTheirUsesAndClassifiesStatus() throws IOException {
    List<ToolCall> calls = ToolCalls.pair(session());

    assertThat(calls).extracting(ToolCall::toolUseId).containsExactly("t1", "t2", "t3", "t4", "zz");

    ToolCall ok = calls.get(0);
    assertThat(ok.status()).isEqualTo(ToolCall.Status.OK);
    assertThat(ok.name()).isEqualTo("Bash");
    assertThat(ok.resultEntryUuid()).isEqualTo("u2");
    assertThat(ok.latency()).isEqualTo(Duration.ofSeconds(1));

    ToolCall error = calls.get(1);
    assertThat(error.status()).isEqualTo(ToolCall.Status.ERROR);
    assertThat(error.latency()).isEqualTo(Duration.ofSeconds(3));

    // interrupted, then answered late: the late result attaches to its call, status stays
    ToolCall interrupted = calls.get(2);
    assertThat(interrupted.status()).isEqualTo(ToolCall.Status.INTERRUPTED);
    assertThat(interrupted.name()).isEqualTo("Bash");
    assertThat(interrupted.result()).isNotNull();
    assertThat(interrupted.resultEntryUuid()).isEqualTo("u6");
    assertThat(interrupted.latency()).isEqualTo(Duration.ofSeconds(4));

    ToolCall unanswered = calls.get(3);
    assertThat(unanswered.status()).isEqualTo(ToolCall.Status.ORPHAN);
    assertThat(unanswered.result()).isNull();

    ToolCall stray = calls.get(4);
    assertThat(stray.status()).isEqualTo(ToolCall.Status.ORPHAN);
    assertThat(stray.name()).isNull();
    assertThat(stray.entryUuid()).isEqualTo("u5");
  }

  @Test
  void lateResultOfInterruptedCallDoesNotCreateAnOrphan() throws IOException {
    List<ToolCall> calls = ToolCalls.pair(session());

    assertThat(calls)
        .filteredOn(c -> c.status() == ToolCall.Status.ORPHAN)
        .extracting(ToolCall::toolUseId)
        .containsExactly("t4", "zz");
  }

  @Test
  void groupsLinesOfOneResponseAndCountsUsageOnce() throws IOException {
    Session session = session();
    List<AssistantTurn> turns = AssistantTurns.group(session, ToolCalls.pair(session));

    assertThat(turns).hasSize(3);
    AssistantTurn first = turns.get(0);
    assertThat(first.messageId()).isEqualTo("m1");
    assertThat(first.index()).isZero();
    assertThat(first.entries()).hasSize(3);
    assertThat(first.blocks()).hasSize(3);
    assertThat(first.usage()).isEqualTo(new TokenUsage(10, 5, 100, 20));
    assertThat(first.contextTokens()).isEqualTo(130);
    assertThat(first.toolCalls()).extracting(ToolCall::toolUseId).containsExactly("t1", "t2");
    assertThat(first.model()).isEqualTo("claude-test");

    assertThat(turns.get(1).index()).isEqualTo(1);
    assertThat(turns.get(1).toolCalls()).extracting(ToolCall::toolUseId).containsExactly("t3");
    assertThat(turns.get(2).toolCalls()).extracting(ToolCall::toolUseId).containsExactly("t4");
  }
}
