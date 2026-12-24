package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.session.ToolCall;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The file events of git apply, patch, sed and of commands that failed. */
class ShellWriteCommandsTest {

  private static final ObjectMapper JSON = new ObjectMapper();

  private static List<String> events(String command, String result, boolean error) {
    try {
      var input = JSON.createObjectNode().put("command", command);
      var content = JSON.readTree(JSON.writeValueAsString(result));
      ToolCall call =
          new ToolCall(
              "t1",
              "Bash",
              input,
              new ccsa.core.model.ToolResultBlock("t1", content, error, null),
              error ? ToolCall.Status.ERROR : ToolCall.Status.OK,
              null,
              null,
              "e1",
              null,
              null,
              Instant.EPOCH,
              null,
              null,
              null,
              null,
              "/r");
      return FileEventExtractor.eventsOfCall("s", "/r", call, GoldenHarness.CTX).stream()
          .map(e -> e.kind() + " " + e.absPath())
          .toList();
    } catch (JsonProcessingException e) {
      throw new AssertionError(e);
    }
  }

  private static List<String> events(String command) {
    return events(command, "", false);
  }

  @Test
  void sedWithSeveralScripts() {
    assertThat(events("sed -i -e s/a/b/ -e s/c/d/ f.txt")).containsExactly("WRITTEN /r/f.txt");
    assertThat(events("sed -e s/a/b/ -e s/c/d/ f.txt")).containsExactly("READ /r/f.txt");
    assertThat(events("sed -n 1p f.txt")).containsExactly("READ /r/f.txt");
  }

  @Test
  void patchWritesTheOriginalAndReadsThePatch() {
    assertThat(events("patch file.c fix.patch"))
        .containsExactlyInAnyOrder("WRITTEN /r/file.c", "READ /r/fix.patch");
    assertThat(events("patch -p1 -i fix.patch")).containsExactly("READ /r/fix.patch");
    assertThat(events("patch -p1 <<'EOF'\n--- a/x.c\n+++ b/x.c\n@@ -1 +1 @@\nEOF"))
        .containsExactly("WRITTEN /r/x.c");
    assertThat(events("patch --dry-run file.c fix.patch")).isEmpty();
  }

  @Test
  void gitApply() {
    assertThat(events("git apply <<'EOF'\n--- a/s/x.c\n+++ b/s/x.c\nEOF"))
        .containsExactly("WRITTEN /r/s/x.c");
    assertThat(events("git apply -v f.patch", "Applied patch s/y.c cleanly.", false))
        .containsExactly("WRITTEN /r/s/y.c");
    assertThat(events("git apply --check <<'EOF'\n--- a/x.c\n+++ b/x.c\nEOF")).isEmpty();
  }

  @Test
  void aFailedCommandKeepsItsWrites() {
    assertThat(events("cat a.txt > out.txt; false", "Exit code 1", true))
        .containsExactly("WRITTEN /r/out.txt");
    assertThat(events("touch x", "<tool_use_error>blocked</tool_use_error>", true)).isEmpty();
  }
}
