package ccsa.core.pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ccsa.core.session.ToolCall;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

class PatternFileTest {

  private static final ObjectMapper JSON = new ObjectMapper();

  private static ToolCall call(String tool, String inputJson) {
    try {
      JsonNode input = JSON.readTree(inputJson);
      return new ToolCall(
          "t1",
          tool,
          input,
          null,
          ToolCall.Status.OK,
          null,
          null,
          "e1",
          null,
          null,
          null,
          null,
          null,
          null,
          null);
    } catch (Exception e) {
      throw new IllegalArgumentException(e);
    }
  }

  private static String classify(PatternSet set, ToolCall c) {
    return set.match(c).get(0).name();
  }

  private static PatternFile userFile(boolean builtin, PatternDef... defs) {
    return new PatternFile(1, MatchMode.FIRST, builtin, List.of(defs));
  }

  // ---- built-in pack -----------------------------------------------------------------------

  @Test
  void builtinPackCompilesWithoutErrors() {
    PatternSet set = PatternLibrary.compile(PatternFile.empty());
    assertThat(set.names())
        .contains("maven-test", "git-commit", "kubectl-delete", "edit-java", "mcp-any");
  }

  @Test
  void builtinPackClassifiesCommonCalls() {
    PatternSet set = PatternLibrary.compile(PatternFile.empty());
    assertThat(classify(set, call("Bash", "{\"command\":\"mvn -q test\"}")))
        .isEqualTo("maven-test");
    assertThat(classify(set, call("Bash", "{\"command\":\"mvn package\"}")))
        .isEqualTo("maven-build");
    assertThat(classify(set, call("Bash", "{\"command\":\"./gradlew test\"}")))
        .isEqualTo("gradle-test");
    assertThat(classify(set, call("Bash", "{\"command\":\"npm install\"}")))
        .isEqualTo("npm-install");
    assertThat(classify(set, call("Bash", "{\"command\":\"git commit -m x\"}")))
        .isEqualTo("git-commit");
    assertThat(classify(set, call("Bash", "{\"command\":\"git rebase main\"}")))
        .isEqualTo("git-other");
    assertThat(classify(set, call("Bash", "{\"command\":\"kubectl delete pod x\"}")))
        .isEqualTo("kubectl-delete");
    assertThat(classify(set, call("Edit", "{\"file_path\":\"src/Main.java\"}")))
        .isEqualTo("edit-java");
    assertThat(classify(set, call("Write", "{\"file_path\":\"docs/a.md\"}"))).isEqualTo("edit-md");
    assertThat(classify(set, call("Grep", "{\"pattern\":\"foo\"}"))).isEqualTo("search-grep-glob");
    assertThat(classify(set, call("Agent", "{\"subagent_type\":\"Explore\"}")))
        .isEqualTo("agent-task");
    assertThat(classify(set, call("mcp__jira__search", "{\"q\":\"x\"}"))).isEqualTo("mcp-any");
    assertThat(set.match(call("Bash", "{\"command\":\"ls\"}")))
        .extracting(PatternId::name)
        .containsExactly(PatternId.UNCLASSIFIED_NAME);
  }

  @Test
  void builtinFileIsReadOnce() {
    assertThat(PatternLibrary.builtinFile()).isSameAs(PatternLibrary.builtinFile());
  }

  // ---- YAML round trip ---------------------------------------------------------------------

  @Test
  void builtinPackRoundTripsThroughWrite() {
    PatternFile builtin = PatternLibrary.builtinFile();
    String written = PatternFiles.write(builtin);
    PatternFile back = PatternFiles.read(written);

    assertThat(back.patterns()).containsExactlyInAnyOrderElementsOf(builtin.patterns());
    assertThat(back.matchMode()).isEqualTo(builtin.matchMode());
    assertThat(back.builtinPack()).isEqualTo(builtin.builtinPack());
    assertThat(PatternFiles.write(back)).isEqualTo(written);
  }

  @Test
  void writeIsDeterministicWhateverTheOrderOfPatterns() {
    PatternDef a = PatternDef.of("zeta", Syntax.RULE, "Bash(ls:*)");
    PatternDef b = PatternDef.of("alpha", Syntax.RULE, "Bash(cat:*)");
    String ab = PatternFiles.write(userFile(false, a, b));
    String ba = PatternFiles.write(userFile(false, b, a));
    assertThat(ab).isEqualTo(ba);
    assertThat(ab.indexOf("alpha")).isLessThan(ab.indexOf("zeta"));
  }

  @Test
  void handWrittenYamlReadsWithDefaults() {
    PatternFile f =
        PatternFiles.read(
            """
            version: 1
            patterns:
              - name: my-glob
                syntax: GLOB
                tool: Read
                expression: "*.log"
                field: file_path
            """);
    assertThat(f.matchMode()).isEqualTo(MatchMode.FIRST);
    assertThat(f.builtinPack()).isTrue();
    PatternDef d = f.patterns().get(0);
    assertThat(d.resultFilter()).isEqualTo(ResultFilter.ANY);
    assertThat(d.priority()).isZero();
    assertThat(d.enabled()).isTrue();
    assertThat(d.version()).isEqualTo(1);
    assertThat(d.group()).isNull();
  }

  @Test
  void fileRulesSectionIsAcceptedAndKeptThroughWrite() {
    PatternFile f =
        PatternFiles.read(
            """
            version: 1
            fileRules:
              - pattern: "Bash(rg*)"
                kind: scanned
                from: output
                parser: grep-prefix
                filter: "!**/node_modules/**"
            """);
    assertThat(f.fileRules()).hasSize(1);
    assertThat(f.fileRules().get(0).get("kind").asText()).isEqualTo("scanned");
    assertThat(f.patterns()).isEmpty();

    String written = PatternFiles.write(f);
    assertThat(written).contains("fileRules:");
    PatternFile back = PatternFiles.read(written);
    assertThat(back.fileRules()).isEqualTo(f.fileRules());
    assertThat(PatternFiles.write(back)).isEqualTo(written);
  }

  @Test
  void fileRulesMustBeAList() {
    assertThatThrownBy(() -> PatternFiles.read("version: 1\nfileRules: {kind: read}\n"))
        .isInstanceOfSatisfying(
            PatternFileException.class,
            e -> assertThat(e.errors()).containsExactly("fileRules: must be a list"));
  }

  @Test
  void writeOmitsFileRulesWhenThereAreNone() {
    assertThat(PatternFiles.write(PatternFile.empty())).doesNotContain("fileRules");
  }

  // ---- validation --------------------------------------------------------------------------

  @Test
  void everyProblemIsReportedAtOnce() {
    String yaml =
        """
        version: 2
        colour: red
        matchMode: SOMETIMES
        patterns:
          - group: build
            syntax: RULE
            expression: "Bash(mvn:*)"
          - name: bad-syntax
            syntax: NOPE
            expression: "x"
            priority: high
          - name: no-expression
            syntax: GLOB
            enabled: maybe
        """;
    assertThatThrownBy(() -> PatternFiles.read(yaml))
        .isInstanceOfSatisfying(
            PatternFileException.class,
            e ->
                assertThat(e.errors())
                    .anySatisfy(m -> assertThat(m).contains("version: must be 1"))
                    .anySatisfy(m -> assertThat(m).contains("unknown key colour"))
                    .anySatisfy(m -> assertThat(m).contains("matchMode: unknown value"))
                    .anySatisfy(m -> assertThat(m).contains("patterns[0]: name is required"))
                    .anySatisfy(m -> assertThat(m).contains("syntax: unknown value \"NOPE\""))
                    .anySatisfy(m -> assertThat(m).contains("priority must be an integer"))
                    .anySatisfy(m -> assertThat(m).contains("expression is required"))
                    .anySatisfy(m -> assertThat(m).contains("enabled must be true or false")));
  }

  @Test
  void invalidYamlIsAnError() {
    assertThatThrownBy(() -> PatternFiles.read("patterns: [unclosed"))
        .isInstanceOf(PatternFileException.class)
        .hasMessageContaining("not valid YAML");
  }

  @Test
  void compileErrorsNameThePattern() {
    PatternFile f = userFile(false, PatternDef.of("broken", Syntax.RULE, "not a rule"));
    assertThatThrownBy(() -> PatternLibrary.compile(f))
        .isInstanceOfSatisfying(
            PatternException.class,
            e ->
                assertThat(e.errors()).extracting(PatternError::pattern).containsExactly("broken"));
  }

  // ---- pack switches and overrides ---------------------------------------------------------

  @Test
  void disabledPackLeavesOnlyTheFilesPatterns() {
    PatternFile f = userFile(false, PatternDef.of("only-ls", Syntax.RULE, "Bash(ls:*)"));
    assertThat(PatternLibrary.effective(f)).extracting(PatternDef::name).containsExactly("only-ls");
    assertThat(PatternLibrary.compile(f).names()).containsExactly("only-ls");
  }

  @Test
  void sameNamedPatternReplacesTheBuiltinOne() {
    PatternFile f =
        userFile(
            true,
            new PatternDef(
                "git-commit",
                "vcs",
                "*",
                Syntax.RULE,
                "Bash(git commit --amend:*)",
                null,
                ResultFilter.ANY,
                40,
                true,
                1));
    PatternSet set = PatternLibrary.compile(f);
    assertThat(set.names().stream().filter("git-commit"::equals)).hasSize(1);
    assertThat(classify(set, call("Bash", "{\"command\":\"git commit -m x\"}")))
        .isEqualTo("git-other");
    assertThat(classify(set, call("Bash", "{\"command\":\"git commit --amend\"}")))
        .isEqualTo("git-commit");
  }

  @Test
  void disabledPatternIsNotCompiled() {
    PatternFile f =
        userFile(
            true,
            new PatternDef(
                "git-commit",
                "vcs",
                "*",
                Syntax.RULE,
                "Bash(git commit:*)",
                null,
                ResultFilter.ANY,
                30,
                false,
                1));
    assertThat(PatternLibrary.compile(f).names()).doesNotContain("git-commit");
  }

  // ---- per-MCP-server patterns -------------------------------------------------------------

  @Test
  void mcpPatternPerSeenServerBeatsGenericMcpAny() {
    PatternSet set =
        PatternLibrary.compile(
            PatternFile.empty(),
            List.of("Bash", "mcp__jira__search", "mcp__jira__get", "mcp__github__create_issue"));
    assertThat(set.names()).contains("mcp-jira", "mcp-github", "mcp-any");
    assertThat(classify(set, call("mcp__jira__search", "{}"))).isEqualTo("mcp-jira");
    assertThat(classify(set, call("mcp__github__create_issue", "{}"))).isEqualTo("mcp-github");
  }

  @Test
  void unseenMcpServerFallsBackToGenericMcpAny() {
    PatternSet set = PatternLibrary.compile(PatternFile.empty(), List.of("mcp__jira__search"));
    assertThat(set.names()).doesNotContain("mcp-other");
    assertThat(classify(set, call("mcp__other__x", "{}"))).isEqualTo("mcp-any");
  }

  @Test
  void serverNameWithUnderscoresIsKeptWhole() {
    PatternSet set =
        PatternLibrary.compile(PatternFile.empty(), List.of("mcp__claude_ai_Claude_Docs__batch"));
    assertThat(set.names()).contains("mcp-claude_ai_Claude_Docs");
    assertThat(classify(set, call("mcp__claude_ai_Claude_Docs__batch", "{}")))
        .isEqualTo("mcp-claude_ai_Claude_Docs");
  }

  @Test
  void generatedNameTakenByTheFileIsSkipped() {
    PatternFile f = userFile(true, PatternDef.of("mcp-jira", Syntax.RULE, "mcp__jira__*(*)"));
    PatternSet set = PatternLibrary.compile(f, List.of("mcp__jira__search"));
    assertThat(set.names().stream().filter("mcp-jira"::equals)).hasSize(1);
  }

  @Test
  void compileWithoutSeenToolsAddsNoServerPatterns() {
    assertThat(PatternLibrary.compile(PatternFile.empty(), List.of()).names())
        .isEqualTo(PatternLibrary.compile(PatternFile.empty()).names());
  }

  @Test
  void mcpServerPatternsIgnoreNonMcpAndMalformedNames() {
    assertThat(
            PatternLibrary.mcpServerPatterns(
                    List.of("Bash", "mcp__", "mcp____x", "mcp__bad*name__x", "mcp__ok__y"),
                    List.of())
                .stream()
                .map(PatternDef::name))
        .containsExactly("mcp-ok");
  }
}
