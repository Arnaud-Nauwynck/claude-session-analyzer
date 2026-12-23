package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.extract.ModifiedFileRow.Op;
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

class ModifiedFilesExtractorTest {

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

  /** A tool result; {@code extra} is raw JSON members added to the entry, such as toolUseResult. */
  private String result(String id, String text, boolean isError, String extra) {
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
        + "\""
        + extra
        + "}";
  }

  private String result(String id, String text, boolean isError) {
    return result(id, text, isError, "");
  }

  private String ts() {
    return String.format("2026-01-01T10:%02d:00.000Z", n);
  }

  private List<ModifiedFileRow> rows(String... lines) throws IOException {
    Path file = dir.resolve("s1.jsonl");
    Files.write(file, List.of(lines));
    Session s = SessionAssembler.assemble("s1", new ArrayList<>(List.of(SourceFile.read(file))));
    return new ModifiedFilesExtractor().extract(s, GoldenHarness.CTX).toList();
  }

  private static ModifiedFileRow find(List<ModifiedFileRow> rows, String repoRel) {
    return rows.stream()
        .filter(r -> r.repoRelPath().equals(repoRel))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no row for " + repoRel + " in " + rows));
  }

  private static final String WRITE_NEW =
      "{\"file_path\":\"src/New.java\",\"content\":\"a\\nb\\n\"}";

  @Test
  void writeOfANewFileIsCreate() throws IOException {
    ModifiedFileRow r =
        find(
            rows(
                use("w1", "Write", WRITE_NEW),
                result("w1", "ok", false, ",\"toolUseResult\":{\"type\":\"create\"}")),
            "src/New.java");
    assertThat(r.op()).isEqualTo(Op.CREATE);
    assertThat(r.editCount()).isEqualTo(1);
    assertThat(r.linesAdded()).isEqualTo(2);
    assertThat(r.failed()).isFalse();
    assertThat(r.heuristicOnly()).isFalse();
  }

  @Test
  void failedFirstWriteDoesNotMeanTheFileIsNew() throws IOException {
    ModifiedFileRow r =
        find(
            rows(
                use("w1", "Write", WRITE_NEW),
                result("w1", "File has not been read yet", true),
                use(
                    "e1",
                    "Edit",
                    "{\"file_path\":\"src/New.java\",\"old_string\":\"a\",\"new_string\":\"b\"}"),
                result("e1", "ok", false)),
            "src/New.java");
    assertThat(r.op()).isEqualTo(Op.UPDATE);
  }

  @Test
  void writeResultSaysUpdateWins() throws IOException {
    ModifiedFileRow r =
        find(
            rows(
                use("w2", "Write", "{\"file_path\":\"src/Old.java\",\"content\":\"x\\n\"}"),
                result("w2", "ok", false, ",\"toolUseResult\":{\"type\":\"update\"}")),
            "src/Old.java");
    assertThat(r.op()).isEqualTo(Op.UPDATE);
  }

  @Test
  void editAfterReadIsUpdateAndSumsLines() throws IOException {
    String edit1 =
        "{\"file_path\":\"src/A.java\",\"old_string\":\"a\\n\",\"new_string\":\"a\\nb\\nc\\n\"}";
    String edit2 = "{\"file_path\":\"src/A.java\",\"old_string\":\"c\\n\",\"new_string\":\"\"}";
    ModifiedFileRow r =
        find(
            rows(
                use("r1", "Read", "{\"file_path\":\"src/A.java\"}"),
                result("r1", "1\\ta", false),
                use("e1", "Edit", edit1),
                result("e1", "ok", false),
                use("e2", "Edit", edit2),
                result("e2", "ok", false)),
            "src/A.java");
    assertThat(r.op()).isEqualTo(Op.UPDATE);
    assertThat(r.editCount()).isEqualTo(2);
    assertThat(r.linesAdded()).isEqualTo(2);
    assertThat(r.linesRemoved()).isEqualTo(1);
    assertThat(r.toolUseId()).isEqualTo("e1");
  }

  /** Acceptance: a fixture with a failed Edit shows failed=true. */
  @Test
  void failedEditSetsFailedEvenWithoutSuccess() throws IOException {
    ModifiedFileRow r =
        find(
            rows(
                use(
                    "e3",
                    "Edit",
                    "{\"file_path\":\"src/B.java\",\"old_string\":\"x\",\"new_string\":\"y\"}"),
                result("e3", "String to replace not found", true)),
            "src/B.java");
    assertThat(r.failed()).isTrue();
    assertThat(r.editCount()).isZero();
    assertThat(r.op()).isEqualTo(Op.UPDATE);
  }

  @Test
  void failedAttemptAfterSuccessKeepsTheSuccessCount() throws IOException {
    ModifiedFileRow r =
        find(
            rows(
                use(
                    "e4",
                    "Edit",
                    "{\"file_path\":\"src/C.java\",\"old_string\":\"x\\n\","
                        + "\"new_string\":\"y\\n\"}"),
                result("e4", "ok", false),
                use(
                    "e5",
                    "Edit",
                    "{\"file_path\":\"src/C.java\",\"old_string\":\"q\",\"new_string\":\"r\"}"),
                result("e5", "not found", true)),
            "src/C.java");
    assertThat(r.failed()).isTrue();
    assertThat(r.editCount()).isEqualTo(1);
  }

  @Test
  void bashRmIsDeleteAndHeuristicOnly() throws IOException {
    ModifiedFileRow r =
        find(
            rows(
                use("b1", "Bash", "{\"command\":\"rm -f src/Gone.java\"}"),
                result("b1", "", false)),
            "src/Gone.java");
    assertThat(r.op()).isEqualTo(Op.DELETE);
    assertThat(r.heuristicOnly()).isTrue();
    assertThat(r.exactEvents()).isZero();
    assertThat(r.heuristicEvents()).isEqualTo(1);
  }

  @Test
  void readsAloneGiveNoRow() throws IOException {
    assertThat(
            rows(use("r2", "Read", "{\"file_path\":\"src/R.java\"}"), result("r2", "1\\tx", false)))
        .isEmpty();
  }

  @Test
  void rowsAreOrderedByFirstTimeThenPath() throws IOException {
    List<ModifiedFileRow> rows =
        rows(
            use("w3", "Write", "{\"file_path\":\"src/Z.java\",\"content\":\"z\\n\"}"),
            result("w3", "ok", false),
            use("w4", "Write", "{\"file_path\":\"src/A.java\",\"content\":\"a\\n\"}"),
            result("w4", "ok", false));
    assertThat(rows)
        .extracting(ModifiedFileRow::repoRelPath)
        .containsExactly("src/Z.java", "src/A.java");
  }
}
