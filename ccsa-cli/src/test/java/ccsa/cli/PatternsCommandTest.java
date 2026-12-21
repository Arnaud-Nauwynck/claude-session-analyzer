package ccsa.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PatternsCommandTest {

  @TempDir Path tmp;

  /** Runs the CLI with stderr captured; returns the captured text and stores the exit code. */
  private static String run(int[] exitCode, String... args) {
    PrintStream original = System.err;
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    System.setErr(new PrintStream(buf, true, StandardCharsets.UTF_8));
    try {
      exitCode[0] = Main.run(args);
    } finally {
      System.setErr(original);
    }
    return buf.toString(StandardCharsets.UTF_8);
  }

  @Test
  void invalidPatternFileIsReportedAndExitsTwo() throws IOException {
    Path file = tmp.resolve("patterns.yaml");
    Files.writeString(file, "version: 1\nbogus: 1\n", StandardCharsets.UTF_8);
    int[] exit = new int[1];

    String err =
        run(
            exit,
            "patterns",
            "test",
            "Bash(ls*)",
            "--patterns",
            file.toString(),
            "--config-dir",
            tmp.toString());

    assertThat(exit[0]).isEqualTo(2);
    assertThat(err).contains("unknown key bogus");
  }

  @Test
  void unreadablePatternFileExitsOne() {
    int[] exit = new int[1];

    String err =
        run(
            exit,
            "patterns",
            "test",
            "Bash(ls*)",
            "--patterns",
            tmp.resolve("missing.yaml").toString(),
            "--config-dir",
            tmp.toString());

    assertThat(exit[0]).isEqualTo(1);
    assertThat(err).contains("cannot read");
  }
}
