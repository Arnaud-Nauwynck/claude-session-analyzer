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

class FileReadExtractorTest {

  private static final String CWD = "/home/u/proj";

  @TempDir Path dir;

  private int n;

  private String use(String id, String name, String inputJson) {
    n++;
    return "{\"parentUuid\":null,\"isSidechain\":false,\"sessionId\":\"s1\",\"cwd\":\""
        + CWD
        + "\",\"type\":\"assistant\",\"message\":{\"id\":\"m"
        + id
        + "\",\"type\":\"message\","
        + "\"role\":\"assistant\",\"model\":\"claude-x\",\"content\":[{\"type\":\"tool_use\","
        + "\"id\":\""
        + id
        + "\",\"name\":\""
        + name
        + "\",\"input\":"
        + inputJson
        + "}]},"
        + "\"uuid\":\"a"
        + n
        + "\",\"timestamp\":\""
        + ts()
        + "\"}";
  }

  /** A tool result; {@code text} uses JSON escapes for newlines. */
  private String result(String id, String text, boolean isError) {
    n++;
    return "{\"parentUuid\":null,\"isSidechain\":false,\"sessionId\":\"s1\",\"cwd\":\""
        + CWD
        + "\",\"type\":\"user\",\"message\":{\"role\":\"user\","
        + "\"content\":[{\"type\":\"tool_result\","
        + "\"tool_use_id\":\""
        + id
        + "\",\"content\":\""
        + text
        + "\",\"is_error\":"
        + isError
        + "}]},\"uuid\":\"u"
        + n
        + "\",\"timestamp\":\""
        + ts()
        + "\"}";
  }

  private String ts() {
    return String.format("2026-01-01T10:%02d:00.000Z", n);
  }

  private List<FileReadRow> rows(String... lines) throws IOException {
    Path file = dir.resolve("s1.jsonl");
    Files.write(file, List.of(lines));
    Session s = SessionAssembler.assemble("s1", new ArrayList<>(List.of(SourceFile.read(file))));
    return new FileReadExtractor().extract(s, GoldenHarness.CTX).toList();
  }

  private static FileReadRow find(List<FileReadRow> rows, String repoRel) {
    return rows.stream()
        .filter(r -> r.repoRelPath().equals(repoRel))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no row for " + repoRel + " in " + rows));
  }

  /** Acceptance: Read with offset and limit counts the lines it asked for. */
  @Test
  void readWithOffsetAndLimitCountsRequestedLines() throws IOException {
    FileReadRow r =
        find(
            rows(
                use("r1", "Read", "{\"file_path\":\"src/A.java\",\"offset\":10,\"limit\":5}"),
                result("r1", "10\\tx\\n11\\ty\\n12\\tz\\n13\\tw\\n14\\tv", false),
                use("r2", "Read", "{\"file_path\":\"src/A.java\",\"limit\":3}"),
                result("r2", "1\\ta\\n2\\tb\\n3\\tc", false)),
            "src/A.java");
    assertThat(r.readCount()).isEqualTo(2);
    assertThat(r.scanCount()).isZero();
    assertThat(r.linesRequested()).isEqualTo(8L);
    assertThat(r.toolUseId()).isEqualTo("r1");
    assertThat(r.heuristicOnly()).isFalse();
  }

  /** A Read without limit requests the whole file: the numbered lines of the result. */
  @Test
  void readWithoutLimitCountsWholeFileLines() throws IOException {
    FileReadRow r =
        find(
            rows(
                use("r3", "Read", "{\"file_path\":\"src/B.java\"}"),
                result("r3", "1\\ta\\n2\\tb\\n3\\tc", false)),
            "src/B.java");
    assertThat(r.linesRequested()).isEqualTo(3L);
  }

  @Test
  void grepAndGlobAreScansNotReads() throws IOException {
    FileReadRow r =
        find(
            rows(
                use("g1", "Grep", "{\"pattern\":\"x\",\"output_mode\":\"files_with_matches\"}"),
                result("g1", "src/C.java", false)),
            "src/C.java");
    assertThat(r.scanCount()).isEqualTo(1);
    assertThat(r.readCount()).isZero();
    assertThat(r.linesRequested()).isNull();
  }

  @Test
  void bashCatIsHeuristicRead() throws IOException {
    FileReadRow r =
        find(
            rows(
                use("b1", "Bash", "{\"command\":\"cat src/D.java\"}"),
                result("b1", "class D {}", false)),
            "src/D.java");
    assertThat(r.readCount()).isEqualTo(1);
    assertThat(r.heuristicOnly()).isTrue();
    assertThat(r.heuristicEvents()).isEqualTo(1);
    assertThat(r.linesRequested()).isNull();
  }

  @Test
  void failedReadGivesNoRow() throws IOException {
    assertThat(
            rows(
                use("r4", "Read", "{\"file_path\":\"src/E.java\"}"),
                result("r4", "File does not exist", true)))
        .isEmpty();
  }

  @Test
  void rowsAreOrderedByFirstTimeThenPath() throws IOException {
    List<FileReadRow> rows =
        rows(
            use("r5", "Read", "{\"file_path\":\"src/Z.java\"}"),
            result("r5", "1\\tz", false),
            use("r6", "Read", "{\"file_path\":\"src/A.java\"}"),
            result("r6", "1\\ta", false));
    assertThat(rows)
        .extracting(FileReadRow::repoRelPath)
        .containsExactly("src/Z.java", "src/A.java");
  }
}
