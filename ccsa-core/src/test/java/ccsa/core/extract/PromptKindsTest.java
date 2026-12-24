package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.session.Session;
import ccsa.core.session.SessionAssembler;
import ccsa.core.session.SourceFile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Which user entries are prompts, and which prompt a tool call belongs to. */
class PromptKindsTest {

  @TempDir Path dir;

  private final List<String> lines = new ArrayList<>();

  private void user(String uuid, String parent, String text, String extra) {
    lines.add(
        "{\"type\":\"user\",\"sessionId\":\"s\",\"uuid\":\""
            + uuid
            + "\",\"parentUuid\":"
            + (parent == null ? "null" : "\"" + parent + "\"")
            + extra
            + ",\"message\":{\"role\":\"user\",\"content\":\""
            + text
            + "\"}}");
  }

  private void toolUse(String uuid, String parent, String id) {
    lines.add(
        "{\"type\":\"assistant\",\"sessionId\":\"s\",\"uuid\":\""
            + uuid
            + "\",\"parentUuid\":\""
            + parent
            + "\",\"message\":{\"id\":\"m"
            + uuid
            + "\",\"role\":\"assistant\",\"content\":[{\"type\":\"tool_use\",\"id\":\""
            + id
            + "\",\"name\":\"Bash\",\"input\":{\"command\":\"ls\"}}]}}");
  }

  private Session session() throws IOException {
    Path file = Files.write(dir.resolve("s.jsonl"), lines);
    return SessionAssembler.assemble("s", List.of(SourceFile.read(file)));
  }

  @Test
  void onlyWhatTheUserAskedCounts() throws IOException {
    user("u1", null, "<command-name>/clear</command-name>", "");
    user("u2", "u1", "<local-command-stdout></local-command-stdout>", "");
    user("u3", "u2", "summary of the past", ",\"isCompactSummary\":true");
    user("u4", "u3", "<task-notification>done</task-notification>", "");
    user(
        "u5",
        "u4",
        "<command-message>next-bead</command-message>"
            + "<command-name>/next-bead</command-name><command-args>x</command-args>",
        "");

    var row =
        new SessionSummaryExtractor()
            .extract(session(), GoldenHarness.CTX)
            .findFirst()
            .orElseThrow();

    assertThat(row.userPrompts()).isEqualTo(1);
    assertThat(row.title()).isEqualTo("/next-bead x");
  }

  @Test
  void theAiTitleWinsOverTheFirstPrompt() throws IOException {
    user("u1", null, "hello", "");
    lines.add("{\"type\":\"ai-title\",\"aiTitle\":\"Greeting\",\"sessionId\":\"s\"}");

    assertThat(
            new SessionSummaryExtractor()
                .extract(session(), GoldenHarness.CTX)
                .map(SessionSummaryRow::title))
        .containsExactly("Greeting");
  }

  @Test
  void eachCallOfAForkHasThePromptOfItsOwnBranch() throws IOException {
    user("p1", null, "first branch", "");
    user("p2", null, "second branch", "");
    // the call of the first branch comes after the prompt of the second one in the file
    toolUse("a1", "p1", "t1");
    toolUse("a2", "p2", "t2");

    assertThat(new ToolCallExtractor().extract(session(), GoldenHarness.CTX))
        .extracting(ToolCallRow::toolUseId, ToolCallRow::promptUuid)
        .containsExactlyInAnyOrder(
            org.assertj.core.groups.Tuple.tuple("t1", "p1"),
            org.assertj.core.groups.Tuple.tuple("t2", "p2"));
  }
}
