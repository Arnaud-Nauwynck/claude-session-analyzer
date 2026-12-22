package ccsa.cli;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.fixtures.Corpus;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The pattern file as the {@code extract} and {@code digest} commands load it. */
class RunPatternsTest {

  private static final String FIXTURE = "real-07-1159a48f";

  @TempDir Path tmp;

  /** Runs the CLI with stdout and stderr captured. */
  private record Run(int code, String out, String err) {}

  private static Run run(String... args) {
    PrintStream oldOut = System.out;
    PrintStream oldErr = System.err;
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    ByteArrayOutputStream err = new ByteArrayOutputStream();
    System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
    System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
    try {
      int code = Main.run(args);
      return new Run(
          code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    } finally {
      System.setOut(oldOut);
      System.setErr(oldErr);
    }
  }

  private static String configDir() {
    return Corpus.materialize(FIXTURE).resolve("claude").toAbsolutePath().toString();
  }

  @Test
  void invalidPatternFileStopsExtractWithExitTwo() throws Exception {
    Path file = tmp.resolve("patterns.yaml");
    Files.writeString(file, "version: 1\nbogus: 1\n", StandardCharsets.UTF_8);

    Run r =
        run(
            "extract",
            "E04",
            "1159a48f",
            "--config-dir",
            configDir(),
            "--patterns",
            file.toString());

    assertThat(r.code()).isEqualTo(2);
    assertThat(r.err()).contains("ccsa extract: ").contains("unknown key bogus");
    assertThat(r.out()).isEmpty();
  }

  @Test
  void invalidPatternFileStopsDigestWithExitTwo() throws Exception {
    Path file = tmp.resolve("patterns.yaml");
    Files.writeString(file, "version: 1\nbogus: 1\n", StandardCharsets.UTF_8);

    Run r = run("digest", "1159a48f", "--config-dir", configDir(), "--patterns", file.toString());

    assertThat(r.code()).isEqualTo(2);
    assertThat(r.err()).contains("ccsa digest: ").contains("unknown key bogus");
    assertThat(r.out()).isEmpty();
  }

  @Test
  void unreadablePatternFileExitsOne() {
    Run r =
        run(
            "extract",
            "E04",
            "1159a48f",
            "--config-dir",
            configDir(),
            "--patterns",
            tmp.resolve("missing.yaml").toString());

    assertThat(r.code()).isEqualTo(1);
    assertThat(r.err()).contains("cannot read");
  }

  @Test
  void validPatternFileLetsExtractRun() throws Exception {
    Path file = tmp.resolve("patterns.yaml");
    Files.writeString(
        file,
        """
        version: 1
        patterns:
          - name: my-git
            group: build
            syntax: RULE
            expression: "Bash(git*)"
            priority: 10
        """,
        StandardCharsets.UTF_8);

    Run plain = run("extract", "E04", "1159a48f", "--config-dir", configDir());
    Run withFile =
        run(
            "extract",
            "E04",
            "1159a48f",
            "--config-dir",
            configDir(),
            "--patterns",
            file.toString());

    assertThat(withFile.code()).isZero();
    assertThat(withFile.err()).isEmpty();
    assertThat(withFile.out()).isEqualTo(plain.out());
  }
}
