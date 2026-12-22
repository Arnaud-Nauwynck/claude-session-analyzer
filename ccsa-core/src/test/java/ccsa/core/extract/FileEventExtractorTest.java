package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.context.ExtractContext;
import ccsa.core.extract.FileEventRow.Confidence;
import ccsa.core.extract.FileEventRow.Kind;
import ccsa.core.extract.FileEventRow.Source;
import ccsa.core.session.Session;
import ccsa.core.session.SessionAssembler;
import ccsa.core.session.SourceFile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileEventExtractorTest {

  private static final String CWD = "/home/u/proj";

  @TempDir Path dir;

  private int n;

  /** One assistant entry holding a tool_use. */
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

  /** One user entry holding the tool_result of a call; {@code content} is a JSON string value. */
  private String result(String id, String contentJson, boolean isError) {
    n++;
    return "{\"parentUuid\":null,\"isSidechain\":false,\"sessionId\":\"s1\",\"cwd\":\""
        + CWD
        + "\",\"type\":\"user\",\"message\":{\"role\":\"user\","
        + "\"content\":[{\"type\":\"tool_result\","
        + "\"tool_use_id\":\""
        + id
        + "\",\"content\":"
        + contentJson
        + ",\"is_error\":"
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

  private static String json(String text) {
    return "\""
        + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\t", "\\t")
        + "\"";
  }

  /** The events of a session made of the given lines. */
  private List<FileEventRow> events(String... lines) throws IOException {
    Path file = dir.resolve("s1.jsonl");
    Files.write(file, List.of(lines));
    Session s = SessionAssembler.assemble("s1", new ArrayList<>(List.of(SourceFile.read(file))));
    return new FileEventExtractor().extract(s, GoldenHarness.CTX).toList();
  }

  private static FileEventRow find(List<FileEventRow> rows, String repoRel, Kind kind) {
    return rows.stream()
        .filter(r -> r.repoRelPath().equals(repoRel) && r.kind() == kind)
        .findFirst()
        .orElseThrow(() -> new AssertionError("no " + kind + " of " + repoRel + " in " + rows));
  }

  // ---- Built-in tool rules: exact ---------------------------------------------------------

  @Test
  void readCountsNumberedResultLines() throws IOException {
    List<FileEventRow> rows =
        events(
            use("r1", "Read", "{\"file_path\":\"src/A.java\"}"),
            result("r1", json("1\tclass A {}\n2\t}\n"), false));
    FileEventRow r = find(rows, "src/A.java", Kind.READ);
    assertThat(r.lines()).isEqualTo(2L);
    assertThat(r.confidence()).isEqualTo(Confidence.EXACT);
    assertThat(r.source()).isEqualTo(Source.TOOL);
    assertThat(r.absPath()).isEqualTo(CWD + "/src/A.java");
  }

  @Test
  void editCountsLineDiffs() throws IOException {
    List<FileEventRow> rows =
        events(
            use(
                "e1",
                "Edit",
                "{\"file_path\":\"src/A.java\",\"old_string\":\"a\\nb\\n\","
                    + "\"new_string\":\"a\\nc\\nd\\n\"}"),
            result("e1", json("ok"), false));
    FileEventRow r = find(rows, "src/A.java", Kind.WRITTEN);
    assertThat(r.linesAdded()).isEqualTo(2L);
    assertThat(r.linesRemoved()).isEqualTo(1L);
  }

  @Test
  void multiEditSumsItsEdits() throws IOException {
    List<FileEventRow> rows =
        events(
            use(
                "m1",
                "MultiEdit",
                "{\"file_path\":\"src/A.java\",\"edits\":["
                    + "{\"old_string\":\"x\",\"new_string\":\"y\\nz\"},"
                    + "{\"old_string\":\"p\\nq\",\"new_string\":\"p\"}]}"),
            result("m1", json("ok"), false));
    FileEventRow r = find(rows, "src/A.java", Kind.WRITTEN);
    assertThat(r.linesAdded()).isEqualTo(2L);
    assertThat(r.linesRemoved()).isEqualTo(2L);
  }

  @Test
  void writeCountsContentLinesAndRemovesNothing() throws IOException {
    List<FileEventRow> rows =
        events(
            use("w1", "Write", "{\"file_path\":\"src/New.java\",\"content\":\"x\\ny\\n\"}"),
            result("w1", json("ok"), false));
    FileEventRow r = find(rows, "src/New.java", Kind.WRITTEN);
    assertThat(r.linesAdded()).isEqualTo(2L);
    assertThat(r.linesRemoved()).isEqualTo(0L);
  }

  @Test
  void grepFilesWithMatchesYieldsOneScannedPathPerLine() throws IOException {
    List<FileEventRow> rows =
        events(
            use("g1", "Grep", "{\"pattern\":\"TODO\",\"output_mode\":\"files_with_matches\"}"),
            result("g1", json("src/A.java\nsrc/B.java\n"), false));
    assertThat(rows)
        .extracting(FileEventRow::repoRelPath)
        .containsExactly("src/A.java", "src/B.java");
    assertThat(rows).allSatisfy(r -> assertThat(r.kind()).isEqualTo(Kind.SCANNED));
  }

  @Test
  void grepContentCountsMatchedLinesPerFile() throws IOException {
    List<FileEventRow> rows =
        events(
            use("g2", "Grep", "{\"pattern\":\"x\",\"output_mode\":\"content\"}"),
            result("g2", json("src/A.java:3:foo\nsrc/A.java:9:bar\nsrc/B.java:1:x\n"), false));
    assertThat(find(rows, "src/A.java", Kind.SCANNED).lines()).isEqualTo(2L);
    assertThat(find(rows, "src/B.java", Kind.SCANNED).lines()).isEqualTo(1L);
  }

  @Test
  void grepCountModeGivesTheCountPerFile() throws IOException {
    List<FileEventRow> rows =
        events(
            use("g3", "Grep", "{\"pattern\":\"x\",\"output_mode\":\"count\"}"),
            result("g3", json("src/A.java:4\nsrc/B.java:0\n"), false));
    assertThat(find(rows, "src/A.java", Kind.SCANNED).lines()).isEqualTo(4L);
  }

  @Test
  void globAndLsScan() throws IOException {
    List<FileEventRow> rows =
        events(
            use("gl", "Glob", "{\"pattern\":\"**/*.java\"}"),
            result("gl", json("src/A.java\n"), false),
            use("ls", "LS", "{\"path\":\"src\"}"),
            result("ls", json("- A.java\n"), false));
    assertThat(find(rows, "src/A.java", Kind.SCANNED)).isNotNull();
    assertThat(find(rows, "src", Kind.SCANNED)).isNotNull();
  }

  @Test
  void truncatedOutputIsFlaggedPartialAndKeepsOnlyPathLikeLines() throws IOException {
    List<FileEventRow> rows =
        events(
            use("p1", "Grep", "{\"pattern\":\"x\",\"output_mode\":\"files_with_matches\"}"),
            result(
                "p1",
                json("<persisted-output>\nOutput too large\nsrc/A.java\n</persisted-output>"),
                false));
    FileEventRow r = find(rows, "src/A.java", Kind.SCANNED);
    assertThat(r.partial()).isTrue();
    assertThat(rows).hasSize(1);
  }

  @Test
  void failedCallsTouchNothing() throws IOException {
    List<FileEventRow> rows =
        events(
            use("f1", "Read", "{\"file_path\":\"src/A.java\"}"),
            result("f1", json("File does not exist"), true));
    assertThat(rows).isEmpty();
  }

  @Test
  void pathOutsideTheRepoIsExternal() throws IOException {
    List<FileEventRow> rows =
        events(
            use("x1", "Read", "{\"file_path\":\"/etc/hosts\"}"),
            result("x1", json("1\tlocalhost\n"), false));
    assertThat(rows)
        .singleElement()
        .satisfies(r -> assertThat(r.repoRelPath()).startsWith("(external)"));
  }

  // ---- Bash heuristics --------------------------------------------------------------------

  @Test
  void bashWritesFromRedirectsAndSedInPlace() throws IOException {
    List<FileEventRow> rows =
        events(
            use("b1", "Bash", "{\"command\":\"echo x > a.txt && sed -i s/a/b/ b.txt\"}"),
            result("b1", json(""), false));
    assertThat(find(rows, "a.txt", Kind.WRITTEN).source()).isEqualTo(Source.BASH_HEURISTIC);
    assertThat(find(rows, "a.txt", Kind.WRITTEN).confidence()).isEqualTo(Confidence.HEURISTIC);
    assertThat(find(rows, "b.txt", Kind.WRITTEN)).isNotNull();
  }

  @Test
  void bashReadsDeletesAndMoves() throws IOException {
    List<FileEventRow> rows =
        events(
            use(
                "b2",
                "Bash",
                "{\"command\":\"cat src/x.txt && head -n 5 src/y.txt && rm -rf build"
                    + " && mv old.txt new/\"}"),
            result("b2", json(""), false));
    assertThat(find(rows, "src/x.txt", Kind.READ)).isNotNull();
    assertThat(find(rows, "src/y.txt", Kind.READ)).isNotNull();
    assertThat(find(rows, "build", Kind.DELETED)).isNotNull();
    assertThat(find(rows, "old.txt", Kind.DELETED)).isNotNull();
    assertThat(find(rows, "new", Kind.WRITTEN)).isNotNull();
  }

  @Test
  void bashScannersTakePathsFromTheirOutput() throws IOException {
    List<FileEventRow> rows =
        events(
            use("b3", "Bash", "{\"command\":\"grep -l foo src/*.java\"}"),
            result("b3", json("src/A.java\nsrc/B.java\n"), false),
            use("b4", "Bash", "{\"command\":\"grep -n foo src/A.java\"}"),
            result("b4", json("src/A.java:3:foo\n"), false));
    assertThat(find(rows, "src/A.java", Kind.SCANNED)).isNotNull();
    assertThat(find(rows, "src/B.java", Kind.SCANNED)).isNotNull();
    assertThat(rows).allSatisfy(r -> assertThat(r.confidence()).isEqualTo(Confidence.HEURISTIC));
  }

  @Test
  void bashScannerInTheMiddleOfAPipelineIsIgnored() throws IOException {
    List<FileEventRow> rows =
        events(
            use("b5", "Bash", "{\"command\":\"grep -l foo src/*.java | wc -l\"}"),
            result("b5", json("2\n"), false));
    assertThat(rows.stream().filter(r -> r.kind() == Kind.SCANNED)).isEmpty();
  }

  @Test
  void bashTargetsWithUnexpandedVariablesAreDropped() throws IOException {
    List<FileEventRow> rows =
        events(
            use(
                "b6",
                "Bash",
                "{\"command\":\"echo x > $P/program/StateCheckpoints.java && cat $F"
                    + " && cat real.txt && cp real.txt `pwd`/copy.txt\"}"),
            result("b6", json(""), false));
    assertThat(rows).noneMatch(r -> r.absPath().contains("$") || r.absPath().contains("`"));
    assertThat(find(rows, "real.txt", Kind.READ)).isNotNull();
    assertThat(rows.stream().filter(r -> r.kind() == Kind.WRITTEN)).isEmpty();
  }

  // ---- Ordering -----------------------------------------------------------------------------

  @Test
  void eventsAreOrderedByTimeToolUseAndPath() throws IOException {
    List<FileEventRow> rows =
        events(
            use("z", "Read", "{\"file_path\":\"src/Z.java\"}"),
            result("z", json("1\tz\n"), false),
            use("a", "Read", "{\"file_path\":\"src/B.java\"}"),
            result("a", json("1\tb\n"), false),
            use("a2", "Read", "{\"file_path\":\"src/A.java\"}"),
            result("a2", json("1\ta\n"), false));
    assertThat(rows)
        .extracting(FileEventRow::absPath)
        .containsExactly(CWD + "/src/Z.java", CWD + "/src/B.java", CWD + "/src/A.java");
  }

  /** As {@link #events}, with the session cwd (and so the repo root) moved to {@code cwd}. */
  private List<FileEventRow> eventsIn(String cwd, String... lines) throws IOException {
    Path file = Files.createDirectories(dir.resolve("moved")).resolve("s1.jsonl");
    Files.write(file, Arrays.stream(lines).map(l -> l.replace(CWD, cwd)).toList());
    Session s = SessionAssembler.assemble("s1", new ArrayList<>(List.of(SourceFile.read(file))));
    ExtractContext ctx =
        ExtractContext.of(
            "/home/ccsa-test",
            "/home/ccsa-test/.claude",
            c -> cwd,
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
    return new FileEventExtractor().extract(s, ctx).toList();
  }

  @Test
  void bashScannerKeepsOnlyKnownExtensionsOrExistingRepoPaths() throws IOException {
    Path repo = Files.createDirectories(dir.resolve("repo"));
    Files.createDirectories(repo.resolve("src"));
    Files.writeString(repo.resolve("src/Util"), "x");
    List<FileEventRow> rows =
        eventsIn(
            repo.toString(),
            use("b6", "Bash", "{\"command\":\"grep -l foo src\"}"),
            result(
                "b6", json("K/V\nMellum.forward\nsrc/Kept.java\nsrc/Util\nsrc/Missing\n"), false));
    assertThat(rows)
        .extracting(FileEventRow::repoRelPath)
        .containsExactlyInAnyOrder("src/Kept.java", "src/Util");
  }
}
