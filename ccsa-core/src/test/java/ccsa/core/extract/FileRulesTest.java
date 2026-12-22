package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ccsa.core.extract.FileEventRow.Confidence;
import ccsa.core.extract.FileEventRow.Kind;
import ccsa.core.extract.FileEventRow.Source;
import ccsa.core.pattern.PatternFileException;
import ccsa.core.pattern.PatternFiles;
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

class FileRulesTest {

  private static final String CWD = "/home/u/proj";

  @TempDir Path dir;

  private int n;

  /** The rules of a pattern file written as YAML, parsed. */
  private static List<FileRule> rules(String fileRulesYaml) {
    return FileRules.parse(
        PatternFiles.read("version: 1\nfileRules:\n" + fileRulesYaml).fileRules());
  }

  private static List<String> errorsOf(String fileRulesYaml) {
    try {
      rules(fileRulesYaml);
    } catch (PatternFileException e) {
      return e.errors();
    }
    throw new AssertionError("no error for " + fileRulesYaml);
  }

  // ---- Parsing ----------------------------------------------------------------------------

  @Test
  void parsesEveryFromAndParser() {
    List<FileRule> rs =
        rules(
            """
            - pattern: "mcp__jira__search(*)"
              kind: read
              from: input
              field: "$.issue.path"
            - pattern: "Bash(rg*)"
              kind: scanned
              from: output
              parser: grep-prefix
              filter: ["!**/node_modules/**", "src/**"]
            - pattern: "Bash(mytool*)"
              kind: read
              from: command-args
            - pattern: "Bash(find*)"
              kind: scanned
              from: output
              parser: regex
              regex: "^(?<path>[^ ]+)$"
            """);
    assertThat(rs).hasSize(4);
    assertThat(rs.get(0).from()).isEqualTo(FileRule.From.INPUT);
    assertThat(rs.get(0).jsonPath()).isEqualTo("$.issue.path");
    assertThat(rs.get(1).parser()).isEqualTo(FileRule.Parser.GREP_PREFIX);
    assertThat(rs.get(1).filters()).hasSize(2);
    assertThat(rs.get(1).filters().get(0).keep()).isFalse();
    assertThat(rs.get(2).from()).isEqualTo(FileRule.From.COMMAND_ARGS);
    assertThat(rs.get(3).parser()).isEqualTo(FileRule.Parser.REGEX);
  }

  @Test
  void reportsEveryProblemInOneError() {
    List<String> errors =
        errorsOf(
            """
            - pattern: "Bash(rg*)"
              kind: sideways
              from: output
              colour: red
            - pattern: "Bash(cat*)"
              kind: read
              from: input
            - pattern: "Bash(sed*)"
              kind: read
              from: output
              parser: regex
              regex: "(no-path-group)"
            """);
    assertThat(errors)
        .anyMatch(e -> e.contains("fileRules[0]") && e.contains("unknown key colour"))
        .anyMatch(e -> e.contains("fileRules[0]") && e.contains("kind sideways"))
        .anyMatch(e -> e.contains("fileRules[1]") && e.contains("needs a field"))
        .anyMatch(e -> e.contains("fileRules[2]") && e.contains("no path group"));
  }

  @Test
  void rejectsFieldOutsideInputAndRegexOutsideRegexParser() {
    List<String> errors =
        errorsOf(
            """
            - pattern: "Bash(a*)"
              kind: read
              from: output
              field: "$.x"
            - pattern: "Bash(b*)"
              kind: read
              from: output
              regex: "(?<path>.*)"
            """);
    assertThat(errors)
        .anyMatch(e -> e.contains("field is only for from input"))
        .anyMatch(e -> e.contains("regex is only for parser regex"));
  }

  @Test
  void rejectsBadPatternAndBadJsonPath() {
    List<String> errors =
        errorsOf(
            """
            - pattern: "Bash(["
              kind: read
              from: command-args
            - pattern: "Bash(x*)"
              kind: read
              from: input
              field: "not a path"
            """);
    assertThat(errors)
        .anyMatch(e -> e.startsWith("fileRules[0]: pattern"))
        .anyMatch(e -> e.contains("fileRules[1]") && e.contains("not a valid JSONPath"));
  }

  @Test
  void rejectsMissingPatternKindAndFrom() {
    assertThatThrownBy(() -> rules("- kind: read\n  from: output\n"))
        .isInstanceOf(PatternFileException.class)
        .hasMessageContaining("pattern is required");
  }

  // ---- Globs and filters ----------------------------------------------------------------

  @Test
  void globRegexMatchesWholePaths() {
    assertThat(FileRule.globRegex("**/node_modules/**").matcher("/r/node_modules/x/y.js").matches())
        .isTrue();
    assertThat(FileRule.globRegex("**/node_modules/**").matcher("/r/src/a.js").matches()).isFalse();
    assertThat(FileRule.globRegex("src/*.java").matcher("src/A.java").matches()).isTrue();
    assertThat(FileRule.globRegex("src/*.java").matcher("src/x/A.java").matches()).isFalse();
    assertThat(FileRule.globRegex("src/**").matcher("src/x/A.java").matches()).isTrue();
    assertThat(FileRule.globRegex("a?c").matcher("abc").matches()).isTrue();
  }

  @Test
  void filtersDropPathsAndKeepGlobsRestrict() {
    FileRule drop =
        rules(
                "- pattern: \"Bash(rg*)\"\n  kind: scanned\n  from: output\n  parser: lines\n"
                    + "  filter: [\"!**/node_modules/**\"]\n")
            .get(0);
    assertThat(
            drop.keeps(
                new ccsa.core.context.NormalizedPath(
                    "/r/node_modules/a.js", "node_modules/a.js", null)))
        .isFalse();
    assertThat(drop.keeps(new ccsa.core.context.NormalizedPath("/r/src/a.js", "src/a.js", null)))
        .isTrue();

    FileRule keep =
        rules(
                "- pattern: \"Bash(rg*)\"\n  kind: scanned\n  from: output\n  parser: lines\n"
                    + "  filter: [\"src/**\"]\n")
            .get(0);
    assertThat(keep.keeps(new ccsa.core.context.NormalizedPath("/r/src/a.js", "src/a.js", null)))
        .isTrue();
    assertThat(keep.keeps(new ccsa.core.context.NormalizedPath("/r/docs/a.md", "docs/a.md", null)))
        .isFalse();
  }

  // ---- Extraction -------------------------------------------------------------------------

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

  /** One user entry holding the tool_result of a call; {@code contentJson} is a JSON value. */
  private String result(String id, String contentJson) {
    n++;
    return "{\"parentUuid\":null,\"isSidechain\":false,\"sessionId\":\"s1\",\"cwd\":\""
        + CWD
        + "\",\"type\":\"user\",\"message\":{\"role\":\"user\","
        + "\"content\":[{\"type\":\"tool_result\",\"tool_use_id\":\""
        + id
        + "\",\"content\":"
        + contentJson
        + ",\"is_error\":false}]},\"uuid\":\"u"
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

  private List<FileEventRow> events(List<FileRule> fileRules, String... lines) throws IOException {
    Path file = dir.resolve("s1.jsonl");
    Files.write(file, List.of(lines));
    Session s = SessionAssembler.assemble("s1", new ArrayList<>(List.of(SourceFile.read(file))));
    return new FileEventExtractor().extract(s, GoldenHarness.CTX.withFileRules(fileRules)).toList();
  }

  @Test
  void inputRuleReadsPathFromJsonPath() throws IOException {
    List<FileRule> rs =
        rules(
            "- pattern: \"mcp__jira__search(*)\"\n  kind: read\n  from: input\n"
                + "  field: \"$.issue.path\"\n");
    List<FileEventRow> rows =
        events(
            rs,
            use("j1", "mcp__jira__search", "{\"issue\":{\"path\":\"src/A.java\"}}"),
            result("j1", json("ok")));
    assertThat(rows).hasSize(1);
    FileEventRow r = rows.get(0);
    assertThat(r.repoRelPath()).isEqualTo("src/A.java");
    assertThat(r.kind()).isEqualTo(Kind.READ);
    assertThat(r.source()).isEqualTo(Source.TOOL);
    assertThat(r.confidence()).isEqualTo(Confidence.EXACT);
  }

  @Test
  void outputRuleGrepPrefixWithFilterDropsNodeModules() throws IOException {
    List<FileRule> rs =
        rules(
            "- pattern: \"Bash(mysearch*)\"\n  kind: scanned\n  from: output\n"
                + "  parser: grep-prefix\n  filter: [\"!**/node_modules/**\"]\n");
    List<FileEventRow> rows =
        events(
            rs,
            use("b1", "Bash", "{\"command\":\"mysearch -n foo\"}"),
            result("b1", json("src/A.java:3:foo\nnode_modules/x/B.js:1:foo\n")));
    assertThat(rows).extracting(FileEventRow::repoRelPath).containsExactly("src/A.java");
    assertThat(rows.get(0).source()).isEqualTo(Source.BASH_HEURISTIC);
    assertThat(rows.get(0).confidence()).isEqualTo(Confidence.HEURISTIC);
  }

  @Test
  void regexParserTakesThePathGroup() throws IOException {
    List<FileRule> rs =
        rules(
            "- pattern: \"Bash(find*)\"\n  kind: scanned\n  from: output\n"
                + "  parser: regex\n  regex: \"^found (?<path>\\\\S+)\"\n");
    List<FileEventRow> rows =
        events(
            rs,
            use("f1", "Bash", "{\"command\":\"find . -name x\"}"),
            result("f1", json("found src/Z.java\nnothing here\n")));
    assertThat(rows).extracting(FileEventRow::repoRelPath).containsExactly("src/Z.java");
  }

  @Test
  void commandArgsReadsPositionalArgumentsOfMatchingStages() throws IOException {
    List<FileRule> rs = rules("- pattern: \"Bash(mytool*)\"\n  kind: read\n  from: command-args\n");
    List<FileEventRow> rows =
        events(
            rs,
            use("c1", "Bash", "{\"command\":\"mytool --flag cfg/a.yaml\"}"),
            result("c1", json("ok")));
    assertThat(rows).extracting(FileEventRow::repoRelPath).containsExactly("cfg/a.yaml");
    assertThat(rows.get(0).kind()).isEqualTo(Kind.READ);
    assertThat(rows.get(0).source()).isEqualTo(Source.BASH_HEURISTIC);
  }

  @Test
  void commandArgsSkipsStagesWhoseProgramDoesNotMatchTheSpecifier() throws IOException {
    List<FileRule> rs = rules("- pattern: \"Bash(mytool*)\"\n  kind: read\n  from: command-args\n");
    List<FileEventRow> rows =
        events(
            rs,
            use("c2", "Bash", "{\"command\":\"mytool cfg/a.yaml && echo done\"}"),
            result("c2", json("ok")));
    assertThat(rows).extracting(FileEventRow::repoRelPath).containsExactly("cfg/a.yaml");
  }

  @Test
  void commandArgsOfNestedStagesWithTheSpecifierAreRead() throws IOException {
    List<FileRule> rs = rules("- pattern: \"Bash(mytool*)\"\n  kind: read\n  from: command-args\n");
    List<FileEventRow> rows =
        events(
            rs,
            use("c3", "Bash", "{\"command\":\"mytool cfg/a.yaml && (mytool cfg/b.yaml)\"}"),
            result("c3", json("ok")));
    assertThat(rows)
        .extracting(FileEventRow::repoRelPath)
        .containsExactlyInAnyOrder("cfg/a.yaml", "cfg/b.yaml");
  }

  @Test
  void commandArgsWithSubcommandSpecifierMatchesOnlyThatSubcommand() throws IOException {
    List<FileRule> rs =
        rules("- pattern: \"Bash(git commit:*)\"\n  kind: read\n  from: command-args\n");
    List<FileEventRow> rows =
        events(
            rs,
            use("c4", "Bash", "{\"command\":\"git commit b.txt && git status a.txt\"}"),
            result("c4", json("ok")));
    assertThat(rows).extracting(FileEventRow::repoRelPath).containsExactly("b.txt");
  }

  @Test
  void commandSpecifierIsTheRulePatternSpecifier() {
    FileRule r = rules("- pattern: \"Bash(mytool*)\"\n  kind: read\n  from: command-args\n").get(0);
    assertThat(r.commandSpec()).isEqualTo("mytool*");
    FileRule noSpec =
        new FileRule(
            "x", null, Kind.READ, FileRule.From.COMMAND_ARGS, null, null, null, List.of(), null);
    assertThat(noSpec.commandMatches(List.of())).isTrue();
  }

  @Test
  void ruleDoesNotApplyToOtherTools() throws IOException {
    List<FileRule> rs =
        rules(
            "- pattern: \"mcp__jira__search(*)\"\n  kind: read\n  from: input\n"
                + "  field: \"$.issue.path\"\n");
    List<FileEventRow> rows =
        events(rs, use("x1", "Bash", "{\"command\":\"ls\"}"), result("x1", json("")));
    assertThat(rows).isEmpty();
  }

  @Test
  void ruleAndBuiltInRuleDeduplicateOnKindAndPath() throws IOException {
    // The Read tool already gives a READ of src/A.java; the user rule finds the same path.
    List<FileRule> rs =
        rules("- pattern: \"Read(*)\"\n  kind: read\n  from: input\n  field: \"$.file_path\"\n");
    List<FileEventRow> rows =
        events(
            rs,
            use("r1", "Read", "{\"file_path\":\"src/A.java\"}"),
            result("r1", json("1\tclass A {}\n")));
    assertThat(rows).hasSize(1);
    assertThat(rows.get(0).kind()).isEqualTo(Kind.READ);
    assertThat(rows.get(0).source()).isEqualTo(Source.TOOL);
  }
}
