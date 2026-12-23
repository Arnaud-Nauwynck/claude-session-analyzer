package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.pattern.PatternCompiler;
import ccsa.core.pattern.PatternDef;
import ccsa.core.pattern.Syntax;
import ccsa.core.session.Session;
import ccsa.core.session.SessionAssembler;
import ccsa.core.session.SourceFile;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileEventRulesRegressionTest {

  private static final ObjectMapper JSON = new ObjectMapper();

  @TempDir Path dir;

  private final List<String> lines = new ArrayList<>();

  /** A successful call made from {@code cwd}. */
  private void call(String id, String cwd, String tool, Map<String, ?> input, String output)
      throws IOException {
    add(
        "assistant",
        cwd,
        Map.of(
            "id",
            "m" + id,
            "role",
            "assistant",
            "content",
            List.of(Map.of("type", "tool_use", "id", id, "name", tool, "input", input))));
    add(
        "user",
        cwd,
        Map.of(
            "role",
            "user",
            "content",
            List.of(Map.of("type", "tool_result", "tool_use_id", id, "content", output))));
  }

  private void add(String type, String cwd, Map<String, ?> message) throws IOException {
    ObjectNode line = JSON.createObjectNode();
    line.put("type", type).put("sessionId", "s1").put("cwd", cwd);
    line.put("uuid", "e" + lines.size());
    line.put("timestamp", String.format("2026-01-01T10:%02d:00.000Z", lines.size()));
    line.set("message", JSON.valueToTree(message));
    lines.add(JSON.writeValueAsString(line));
  }

  private List<String> paths() throws IOException {
    Path file = dir.resolve("s1.jsonl");
    Files.write(file, lines);
    Session s = SessionAssembler.assemble("s1", new ArrayList<>(List.of(SourceFile.read(file))));
    return new FileEventExtractor()
        .extract(s, GoldenHarness.CTX)
        .map(FileEventRow::absPath)
        .toList();
  }

  @Test
  void toolMessagesAreNotScannedFiles() throws IOException {
    call("1", "/work/demo", "Glob", Map.of("pattern", "*.x"), "No files found");
    call("2", "/work/demo", "Grep", Map.of("pattern", "x"), "No matches found");
    call(
        "3",
        "/work/demo",
        "Grep",
        Map.of("pattern", "x"),
        "Found 1 file\n/work/demo/A.java\n(Results are truncated. Use a narrower pattern.)");
    assertThat(paths()).containsExactly("/work/demo/A.java");
  }

  @Test
  void contentOfOneFileBelongsToThatFile() throws IOException {
    call(
        "1",
        "/work/demo",
        "Grep",
        Map.of("pattern", "x", "path", "/work/demo/A.java", "output_mode", "content"),
        "3:int x:4: = 1;\n7:x++;");
    assertThat(paths()).containsExactly("/work/demo/A.java");
  }

  @Test
  void relativePathsStartFromTheCwdOfTheCall() throws IOException {
    call("1", "/work/demo", "Bash", Map.of("command", "cat a.txt"), "");
    add("user", "/work/demo/sub", Map.of("role", "user", "content", "again"));
    // the tool_use entry already carries the directory the command moved to
    call("2", "/work/demo/sub/deeper", "Bash", Map.of("command", "cat a.txt; cd deeper"), "");
    assertThat(paths()).containsExactly("/work/demo/a.txt", "/work/demo/sub/a.txt");
  }

  @Test
  void multiEditAndNotebookPatternsMatch() throws IOException {
    call("1", "/w", "MultiEdit", Map.of("file_path", "/w/B.java", "edits", List.of()), "ok");
    call("2", "/w", "NotebookEdit", Map.of("notebook_path", "/w/n.ipynb"), "ok");
    paths();
    Session s =
        SessionAssembler.assemble(
            "s1", new ArrayList<>(List.of(SourceFile.read(dir.resolve("s1.jsonl")))));
    var set =
        PatternCompiler.compile(
            List.of(
                PatternDef.of("java", Syntax.RULE, "Edit|MultiEdit|Write(**/*.java)"),
                PatternDef.of("nb", Syntax.RULE, "NotebookEdit(**/*.ipynb)")),
            ccsa.core.pattern.MatchMode.ALL);
    assertThat(ccsa.core.session.ToolCalls.pair(s))
        .allSatisfy(
            c -> assertThat(set.match(c)).doesNotContain(ccsa.core.pattern.PatternId.UNCLASSIFIED));
  }
}
