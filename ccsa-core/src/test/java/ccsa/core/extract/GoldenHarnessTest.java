package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The harness must pass on an exact match and fail on a changed or missing golden file. */
class GoldenHarnessTest {

  @TempDir Path dir;

  @Test
  void matchingGoldenPasses() throws IOException {
    Path golden = dir.resolve("X01.jsonl");
    Files.writeString(golden, "one\ntwo\n");

    assertThat(GoldenHarness.compare("one\ntwo\n", golden)).isEmpty();
  }

  @Test
  void changedGoldenFailsAndPointsAtTheFirstDifference() throws IOException {
    Path golden = dir.resolve("X01.jsonl");
    Files.writeString(golden, "one\ntwo\n");

    assertThat(GoldenHarness.compare("one\nTWO\n", golden))
        .hasValueSatisfying(
            msg -> {
              assertThat(msg).contains("mismatch").contains("line 2");
            });
  }

  @Test
  void missingGoldenFails() {
    assertThat(GoldenHarness.compare("x\n", dir.resolve("none.jsonl")))
        .hasValueSatisfying(msg -> assertThat(msg).contains("missing golden"));
  }

  @Test
  void dummyExtractorRendersOneLinePerToolCall() throws IOException {
    String out =
        GoldenHarness.render(
            new DummyExtractor(), GoldenHarness.sessions("syn-tools-extended", null));

    assertThat(out).isNotEmpty();
    assertThat(out.lines()).allMatch(l -> l.startsWith("{") && l.contains("\"entryUuid\""));
  }
}
