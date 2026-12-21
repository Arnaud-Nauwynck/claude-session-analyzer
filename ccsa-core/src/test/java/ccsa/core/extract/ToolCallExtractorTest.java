package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.session.Session;
import ccsa.core.session.ToolCall;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class ToolCallExtractorTest {

  private static final ObjectMapper JSON = new ObjectMapper();

  /**
   * Status counts checked by hand against the raw JSONL: real-01 has 82 tool uses, each answered
   * once, no errors. real-02 has 105 uses and 2 error results (a third {@code is_error} line has
   * no uuid and is not a transcript entry). real-03 has 111 uses; 3 user interruptions cut 9 of
   * them before their result, and those 9 results come back later as orphan results.
   */
  @Test
  void statusCountsMatchTheHandCheckedExpectations() throws IOException {
    assertThat(statusCounts("real-01-4c4314bf"))
        .isEqualTo(Map.of(ToolCall.Status.OK, 82L));
    assertThat(statusCounts("real-02-ff260299"))
        .isEqualTo(Map.of(ToolCall.Status.OK, 103L, ToolCall.Status.ERROR, 2L));
    assertThat(statusCounts("real-03-097a7ee0"))
        .isEqualTo(
            Map.of(
                ToolCall.Status.OK, 101L,
                ToolCall.Status.ERROR, 1L,
                ToolCall.Status.INTERRUPTED, 9L,
                ToolCall.Status.ORPHAN, 9L));
  }

  @Test
  void orphanRowsHaveUnknownToolAndNoInput() throws IOException {
    List<ToolCallRow> rows = rows("real-03-097a7ee0");
    assertThat(rows.stream().filter(r -> r.status() == ToolCall.Status.ORPHAN))
        .allSatisfy(
            r -> {
              assertThat(r.tool()).isEqualTo("(unknown)");
              assertThat(r.inputDigest()).isNull();
              assertThat(r.input()).isNull();
              assertThat(r.resultBytes()).isPositive();
            });
  }

  @Test
  void digestOfEachToolKind() throws IOException {
    ObjectNode bash = obj("command", "git status");
    assertThat(ToolCallExtractor.digest("Bash", bash)).isEqualTo("git status");

    String longCommand = "x".repeat(300);
    assertThat(ToolCallExtractor.digest("Bash", obj("command", longCommand))).hasSize(200);

    assertThat(ToolCallExtractor.digest("Edit", obj("file_path", "/a/b/C.java")))
        .isEqualTo("/a/b/C.java");

    ObjectNode grep = JSON.createObjectNode().put("pattern", "foo").put("path", "src");
    assertThat(ToolCallExtractor.digest("Grep", grep)).isEqualTo("foo in src");
    assertThat(ToolCallExtractor.digest("Glob", obj("pattern", "**/*.java")))
        .isEqualTo("**/*.java");

    ObjectNode agent =
        JSON.createObjectNode().put("subagent_type", "Explore").put("description", "find it");
    assertThat(ToolCallExtractor.digest("Agent", agent)).isEqualTo("Explore: find it");

    ObjectNode mcp = JSON.createObjectNode();
    mcp.put("count", 3).put("query", "first string");
    assertThat(ToolCallExtractor.digest("mcp__jira__search", mcp)).isEqualTo("first string");

    assertThat(ToolCallExtractor.digest("Unknown", null)).isNull();
  }

  @Test
  void contentFormatFollowsTheToolAndTheFileExtension() {
    assertThat(ToolCallExtractor.contentFormat("Bash", null)).isEqualTo("shell");
    assertThat(ToolCallExtractor.contentFormat("Grep", null)).isEqualTo("grep-prefix");
    assertThat(ToolCallExtractor.contentFormat("Agent", null)).isEqualTo("json");
    assertThat(ToolCallExtractor.contentFormat("Read", obj("file_path", "/x/Main.java")))
        .isEqualTo("java");
    assertThat(ToolCallExtractor.contentFormat("Edit", obj("file_path", "/x/README.MD")))
        .isEqualTo("markdown");
    assertThat(ToolCallExtractor.contentFormat("Write", obj("file_path", "/x/Makefile")))
        .isEqualTo("text");
  }

  @Test
  void cutCountsCodePoints() {
    String emoji = "\uD83D\uDE00".repeat(10);
    assertThat(ToolCallExtractor.cut(emoji, 4)).isEqualTo("\uD83D\uDE00".repeat(4));
    assertThat(ToolCallExtractor.cut("abc", 10)).isEqualTo("abc");
  }

  private static Map<ToolCall.Status, Long> statusCounts(String fixture) throws IOException {
    return rows(fixture).stream()
        .collect(Collectors.groupingBy(ToolCallRow::status, Collectors.counting()));
  }

  private static List<ToolCallRow> rows(String fixture) throws IOException {
    List<ToolCallRow> out = new ArrayList<>();
    ToolCallExtractor extractor = new ToolCallExtractor();
    for (Session s : GoldenHarness.sessions(fixture, null)) {
      extractor.extract(s, GoldenHarness.CTX).forEach(out::add);
    }
    return out;
  }

  private static ObjectNode obj(String key, String value) {
    return JSON.createObjectNode().put(key, value);
  }
}
