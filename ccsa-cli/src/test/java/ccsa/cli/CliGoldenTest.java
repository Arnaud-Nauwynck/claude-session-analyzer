package ccsa.cli;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.context.RepoRootResolver;
import ccsa.core.extract.ExtractorRegistry;
import ccsa.fixtures.Corpus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs the {@code ccsa} command line on the corpus fixtures and compares the output with the golden
 * files of ccsa-core.
 *
 * <p>The run uses the same fixed context as the golden harness: home {@code /home/ccsa-test}, cwd
 * values used as their own repo roots, and an empty repo file index. The fixtures are read from
 * {@code <fixture>/claude}.
 */
class CliGoldenTest {

  private static final Path GOLDEN_DIR =
      Path.of(System.getProperty("golden.dir", "../ccsa-fixtures/src/test/resources/golden"))
          .toAbsolutePath()
          .normalize();

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private String savedHome;
  private RepoRootResolver savedRoots;
  private String savedClaudeDir;
  private Function<String, Set<String>> savedRepoFiles;

  @TempDir Path tmp;

  @BeforeEach
  void fixContext() {
    savedHome = System.getProperty("user.home");
    savedRoots = CliContext.repoRoots;
    System.setProperty("user.home", "/home/ccsa-test");
    CliContext.repoRoots = cwd -> cwd;
    savedRepoFiles = CliContext.repoFiles;
    CliContext.repoFiles = root -> Set.of();
    savedClaudeDir = CliContext.claudeConfigDirForPaths;
    CliContext.claudeConfigDirForPaths = "/home/ccsa-test/.claude";
  }

  @AfterEach
  void restoreContext() {
    System.setProperty("user.home", savedHome);
    CliContext.repoRoots = savedRoots;
    CliContext.repoFiles = savedRepoFiles;
    CliContext.claudeConfigDirForPaths = savedClaudeDir;
  }

  /** The exit code and the standard output of one command line run. */
  record Result(int code, String out) {}

  static Result run(String... args) {
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    PrintStream old = System.out;
    System.setOut(new PrintStream(buf, true, StandardCharsets.UTF_8));
    try {
      int code = Main.run(args);
      return new Result(code, buf.toString(StandardCharsets.UTF_8));
    } finally {
      System.setOut(old);
    }
  }

  /** An OS path: the CLI resolves {@code --config-dir} against the file system, not a jar. */
  static Path configDir(String fixture) {
    return Corpus.materialize(fixture).resolve("claude").toAbsolutePath();
  }

  static boolean updating() {
    return Boolean.getBoolean("golden.update");
  }

  // ---- extract: every registered extract, every session, against the core goldens ------------

  @TestFactory
  Stream<DynamicTest> extractMatchesCoreGolden() {
    return Corpus.fixtures().stream()
        .flatMap(
            f ->
                ExtractorRegistry.load().all().stream()
                    .map(
                        e ->
                            DynamicTest.dynamicTest(
                                e.id() + " / " + f, () -> checkExtract(f, e.id()))));
  }

  private static void checkExtract(String fixture, String extractId) throws IOException {
    Path config = configDir(fixture);
    Path golden = GOLDEN_DIR.resolve(extractId).resolve(fixture + ".jsonl");
    List<String> goldenLines = Files.exists(golden) ? Files.readAllLines(golden) : List.of();
    for (SessionLocator.Located l : SessionLocator.list(config, null)) {
      Result r = run("extract", extractId, l.id(), "--config-dir", config.toString());
      assertThat(r.code()).as("exit code for " + l.id()).isZero();
      StringBuilder expected = new StringBuilder();
      for (String line : goldenLines) {
        JsonNode row = MAPPER.readTree(line);
        if (l.id().equals(row.path("sessionId").asText())) {
          expected.append(line).append('\n');
        }
      }
      assertThat(r.out()).as("rows of " + l.id() + " in " + golden).isEqualTo(expected.toString());
    }
  }

  // ---- digest: the E14 golden files contain each session's digest -----------------------------

  @TestFactory
  Stream<DynamicTest> digestMatchesCoreGolden() {
    return Corpus.fixtures().stream()
        .map(f -> DynamicTest.dynamicTest("digest / " + f, () -> checkDigest(f)));
  }

  private static void checkDigest(String fixture) throws IOException {
    Path config = configDir(fixture);
    String md = Files.readString(GOLDEN_DIR.resolve("E14").resolve(fixture + ".md"));
    String json = Files.readString(GOLDEN_DIR.resolve("E14").resolve(fixture + ".json"));
    for (SessionLocator.Located l : SessionLocator.list(config, null)) {
      Result mdRun = run("digest", l.id(), "--format", "md", "--config-dir", config.toString());
      assertThat(mdRun.code()).isZero();
      assertThat(md).as("md digest of " + l.id()).contains(mdRun.out());
      Result jsonRun = run("digest", l.id(), "--format", "json", "--config-dir", config.toString());
      assertThat(jsonRun.code()).isZero();
      assertThat(json).as("json digest of " + l.id()).contains(jsonRun.out().strip());
    }
  }

  // ---- patterns test: one CLI golden per fixture ----------------------------------------------

  @TestFactory
  Stream<DynamicTest> patternsTestMatchesGolden() {
    return Corpus.fixtures().stream()
        .map(f -> DynamicTest.dynamicTest("patterns test / " + f, () -> checkPatterns(f)));
  }

  private static void checkPatterns(String fixture) throws IOException {
    Path config = configDir(fixture);
    Result r =
        run("patterns", "test", "Bash(*)", "--limit", "5", "--config-dir", config.toString());
    assertThat(r.code()).isZero();
    Path golden = GOLDEN_DIR.resolve("CLI").resolve("patterns-test").resolve(fixture + ".txt");
    if (updating()) {
      Files.createDirectories(golden.getParent());
      Files.writeString(golden, r.out());
      return;
    }
    assertThat(golden).as("golden file").exists();
    assertThat(r.out()).isEqualTo(Files.readString(golden));
  }

  // ---- behaviour and exit codes ----------------------------------------------------------------

  @Test
  void listsTheRegisteredExtracts() {
    Result r = run("extract", "--list");
    assertThat(r.code()).isZero();
    assertThat(r.out()).contains("E04 ModifiedFileRow").contains("E18 FileEventRow");
  }

  @Test
  void noSubagentsLeavesOutAgentRows() throws IOException {
    String fixture = "real-07-1159a48f";
    Path config = configDir(fixture);
    SessionLocator.Located l = SessionLocator.list(config, null).get(0);
    Result all = run("extract", "E04", l.id(), "--config-dir", config.toString());
    Result main =
        run("extract", "E04", l.id(), "--config-dir", config.toString(), "--no-subagents");
    assertThat(all.out()).contains("\"agentId\":\"");
    assertThat(main.out()).doesNotContain("\"agentId\":\"");
    assertThat(main.out().lines().count()).isLessThan(all.out().lines().count());
  }

  @Test
  void unknownExtractIsUsageError() {
    Result r =
        run("extract", "E99", "1159a48f", "--config-dir", configDir("real-07-1159a48f").toString());
    assertThat(r.code()).isEqualTo(2);
  }

  @Test
  void unknownSessionExitsThree() {
    Result r =
        run(
            "extract",
            "E01",
            "no-such-id",
            "--config-dir",
            configDir("real-07-1159a48f").toString());
    assertThat(r.code()).isEqualTo(3);
  }

  @Test
  void ambiguousPrefixIsUsageError() throws IOException {
    Path projects = tmp.resolve("projects").resolve("p");
    Files.createDirectories(projects);
    Files.writeString(projects.resolve("ab1.jsonl"), "");
    Files.writeString(projects.resolve("ab2.jsonl"), "");
    Result r = run("digest", "ab", "--config-dir", tmp.toString());
    assertThat(r.code()).isEqualTo(2);
  }

  @Test
  void invalidPatternIsUsageError() {
    Result r =
        run(
            "patterns",
            "test",
            "Bash(git",
            "--config-dir",
            configDir("real-07-1159a48f").toString());
    assertThat(r.code()).isEqualTo(2);
  }

  @Test
  void unknownFormatIsUsageError() {
    Result r =
        run(
            "digest",
            "1159a48f",
            "--format",
            "xml",
            "--config-dir",
            configDir("real-07-1159a48f").toString());
    assertThat(r.code()).isEqualTo(2);
  }

  @Test
  void csvHasSnakeCaseHeader() {
    Result r =
        run(
            "extract",
            "E04",
            "1159a48f",
            "--format",
            "csv",
            "--config-dir",
            configDir("real-07-1159a48f").toString());
    assertThat(r.code()).isZero();
    assertThat(r.out().lines().findFirst().orElse("")).startsWith("session_id,agent_id,");
  }
}
