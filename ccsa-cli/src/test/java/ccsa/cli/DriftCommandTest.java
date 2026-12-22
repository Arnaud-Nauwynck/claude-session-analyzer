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

class DriftCommandTest {

  @TempDir Path tmp;

  private static final class Run {
    final int exit;
    final String out;

    Run(int exit, String out) {
      this.exit = exit;
      this.out = out;
    }
  }

  private static Run drift(String... args) {
    PrintStream original = System.out;
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    System.setOut(new PrintStream(buf, true, StandardCharsets.UTF_8));
    try {
      String[] full = new String[args.length + 1];
      full[0] = "drift";
      System.arraycopy(args, 0, full, 1, args.length);
      int exit = Main.run(full);
      return new Run(exit, buf.toString(StandardCharsets.UTF_8));
    } finally {
      System.setOut(original);
    }
  }

  private static Path corpus() throws Exception {
    return Path.of(DriftCommandTest.class.getResource("/drift-corpus").toURI());
  }

  @Test
  void textReportMatchesGoldenAndExitsThree() throws Exception {
    String golden =
        Files.readString(
            Path.of(DriftCommandTest.class.getResource("/drift-golden.txt").toURI()),
            StandardCharsets.UTF_8);
    Run r = drift("--config-dir", corpus().toString());
    assertThat(r.exit).isEqualTo(3);
    assertThat(r.out).isEqualTo(golden);
  }

  @Test
  void jsonReportHasSameFindingsAndDriftFlag() throws Exception {
    Run r = drift("--config-dir", corpus().toString(), "--json");
    assertThat(r.exit).isEqualTo(3);
    assertThat(r.out).contains("\"drift\" : true").contains("\"unknown-block-type\"");
    assertThat(r.out).contains("\"name\" : \"user.newField\"").doesNotContain("private text");
  }

  @Test
  void cleanCorpusExitsZero() throws IOException {
    Path dir = tmp.resolve("clean");
    Files.createDirectories(dir.resolve("projects/p"));
    Files.writeString(
        dir.resolve("projects/p/s.jsonl"),
        "{\"type\":\"user\",\"uuid\":\"u\",\"version\":\"2.0.1\",\"message\":{\"role\":\"user\",\"content\":\"hi\"}}\n");
    Run r = drift("--config-dir", dir.toString());
    assertThat(r.exit).isZero();
    assertThat(r.out).contains("drift: none");
  }

  @Test
  void acknowledgedEntryTypesOnlyExitZero() throws IOException {
    Path dir = tmp.resolve("ack");
    Files.createDirectories(dir.resolve("projects/p"));
    Files.writeString(
        dir.resolve("projects/p/s.jsonl"),
        "{\"type\":\"user\",\"uuid\":\"u\",\"version\":\"2.0.1\",\"message\":{\"role\":\"user\",\"content\":\"hi\"}}\n"
            + "{\"type\":\"last-prompt\",\"sessionId\":\"s\",\"version\":\"2.0.1\"}\n");
    Run r = drift("--config-dir", dir.toString());
    assertThat(r.exit).isZero();
    assertThat(r.out).contains("drift: none").contains("last-prompt").contains("acknowledged");
  }

  @Test
  void injectedUnknownEntryTypeStillExitsThree() throws IOException {
    Path dir = tmp.resolve("probe");
    Files.createDirectories(dir.resolve("projects/p"));
    Files.writeString(
        dir.resolve("projects/p/s.jsonl"),
        "{\"type\":\"last-prompt\",\"sessionId\":\"s\",\"version\":\"2.0.1\"}\n"
            + "{\"type\":\"ccsa_drift_probe_unknown\",\"uuid\":\"drift-probe-1\",\"sessionId\":\"drift-probe\"}\n");
    Run r = drift("--config-dir", dir.toString());
    assertThat(r.exit).isEqualTo(3);
  }

  @Test
  void missingProjectsDirExitsOne() {
    Run r = drift("--config-dir", tmp.resolve("nope").toString());
    assertThat(r.exit).isEqualTo(1);
  }
}
