package ccsa.core.pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ccsa.core.session.ToolCall;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import org.junit.jupiter.api.Test;

class PatternSetTest {

  private static final ObjectMapper JSON = new ObjectMapper();

  private static ToolCall call(String tool, String inputJson, ToolCall.Status status) {
    try {
      JsonNode input = JSON.readTree(inputJson);
      return new ToolCall(
          "t1", tool, input, null, status, null, null, "e1", null, null, null, null, null, null,
          null);
    } catch (Exception e) {
      throw new IllegalArgumentException(e);
    }
  }

  private static ToolCall ok(String tool, String inputJson) {
    return call(tool, inputJson, ToolCall.Status.OK);
  }

  private static List<String> names(PatternSet set, ToolCall c) {
    return set.match(c).stream().map(PatternId::name).toList();
  }

  private static PatternSet set(MatchMode mode, PatternDef... defs) {
    return PatternCompiler.compile(List.of(defs), mode);
  }

  private static PatternDef def(String name, Syntax syntax, String tool, String expr) {
    return new PatternDef(name, null, tool, syntax, expr, null, ResultFilter.ANY, 0, true, 1);
  }

  // ---- RULE: Claude Code permission-rule style -------------------------------------------

  @Test
  void ruleSyntaxInBothModes() {
    for (MatchMode mode : MatchMode.values()) {
      PatternSet s =
          set(
              mode,
              def("git-commit", Syntax.RULE, "*", "Bash(git commit:*)"),
              def("mvn-test", Syntax.RULE, "*", "Bash(mvn*test*)"),
              def("java-src", Syntax.RULE, "*", "Edit(src/main/**/*.java)"),
              def("gh", Syntax.RULE, "*", "WebFetch(domain:github.com)"));

      assertThat(names(s, ok("Bash", "{\"command\":\"git commit -m x\"}")))
          .as(mode.toString() + " prefix")
          .containsExactly("git-commit");
      assertThat(names(s, ok("Bash", "{\"command\":\"git commitx\"}")))
          .as(mode.toString() + " prefix is on a word")
          .containsExactly(PatternId.UNCLASSIFIED_NAME);
      assertThat(names(s, ok("Bash", "{\"command\":\"mvn -q test\"}")))
          .as(mode.toString() + " glob in rule")
          .containsExactly("mvn-test");
      assertThat(names(s, ok("Edit", "{\"file_path\":\"src/main/a/B.java\"}")))
          .as(mode.toString() + " ** in rule")
          .containsExactly("java-src");
      assertThat(names(s, ok("WebFetch", "{\"url\":\"https://github.com/x\"}")))
          .as(mode.toString() + " domain")
          .containsExactly("gh");
      assertThat(names(s, ok("WebFetch", "{\"url\":\"https://gitlab.com/x\"}")))
          .as(mode.toString() + " other domain")
          .containsExactly(PatternId.UNCLASSIFIED_NAME);
    }
  }

  @Test
  void ruleEmbedsItsToolOverridingTheToolField() {
    PatternSet s = set(MatchMode.FIRST, def("embedded", Syntax.RULE, "Edit", "Bash(ls *)"));
    assertThat(names(s, ok("Bash", "{\"command\":\"ls -la\"}"))).containsExactly("embedded");
    assertThat(names(s, ok("Edit", "{\"file_path\":\"ls -la\"}")))
        .containsExactly(PatternId.UNCLASSIFIED_NAME);
  }

  // ---- GLOB ------------------------------------------------------------------------------

  @Test
  void globSyntaxInBothModes() {
    for (MatchMode mode : MatchMode.values()) {
      PatternSet s = set(mode, def("ls", Syntax.GLOB, "Bash", "ls *"));
      assertThat(names(s, ok("Bash", "{\"command\":\"ls -la\"}")))
          .as(mode.toString() + " hit")
          .containsExactly("ls");
      assertThat(names(s, ok("Bash", "{\"command\":\"cat x\"}")))
          .as(mode.toString() + " miss")
          .containsExactly(PatternId.UNCLASSIFIED_NAME);
    }
  }

  @Test
  void globToolAlternativesAndWildcards() {
    PatternSet s =
        set(
            MatchMode.FIRST,
            def("write-ish", Syntax.GLOB, "Edit|Write", "*"),
            def("jira", Syntax.GLOB, "mcp__jira__*", "*"));
    assertThat(names(s, ok("Write", "{\"file_path\":\"a\"}"))).containsExactly("write-ish");
    assertThat(names(s, ok("mcp__jira__search", "{\"query\":\"x\"}"))).containsExactly("jira");
    assertThat(names(s, ok("Read", "{\"file_path\":\"a\"}")))
        .containsExactly(PatternId.UNCLASSIFIED_NAME);
  }

  @Test
  void missingFieldNeverMatches() {
    PatternSet s = set(MatchMode.FIRST, def("any", Syntax.GLOB, "Bash", "*"));
    assertThat(names(s, ok("Bash", "{\"description\":\"no command\"}")))
        .containsExactly(PatternId.UNCLASSIFIED_NAME);
  }

  // ---- REGEX -----------------------------------------------------------------------------

  @Test
  void regexSyntaxInBothModes() {
    for (MatchMode mode : MatchMode.values()) {
      PatternSet s =
          set(mode, def("mvn-or-gradle", Syntax.REGEX, "Bash", "^(mvn|gradle)\\b.*\\btest\\b"));
      assertThat(names(s, ok("Bash", "{\"command\":\"mvn -q test\"}")))
          .as(mode.toString())
          .containsExactly("mvn-or-gradle");
      assertThat(names(s, ok("Bash", "{\"command\":\"gradle build\"}")))
          .as(mode.toString())
          .containsExactly(PatternId.UNCLASSIFIED_NAME);
    }
  }

  @Test
  void regexFormOverTheWholeCall() {
    PatternSet s =
        set(
            MatchMode.FIRST,
            def("regex", Syntax.REGEX, "*", "$.input.command =~ /^(mvn|gradle)\\b.*\\btest\\b/"));
    assertThat(names(s, ok("Bash", "{\"command\":\"gradle test\"}"))).containsExactly("regex");
    assertThat(names(s, ok("Bash", "{\"command\":\"make\"}")))
        .containsExactly(PatternId.UNCLASSIFIED_NAME);
  }

  // ---- JSONPATH --------------------------------------------------------------------------

  @Test
  void jsonPathSyntaxInBothModes() {
    for (MatchMode mode : MatchMode.values()) {
      PatternSet s =
          set(
              mode,
              def("explore", Syntax.JSONPATH, "Agent|Task", "$.input.subagent_type == 'Explore'"),
              def("not-explore", Syntax.JSONPATH, "Agent", "$.input.subagent_type != 'Explore'"),
              def("npm", Syntax.JSONPATH, "Bash", "$.input.command =~ /^npm/"));

      assertThat(names(s, ok("Agent", "{\"subagent_type\":\"Explore\"}")))
          .as(mode.toString() + " equals")
          .containsExactly("explore");
      assertThat(names(s, ok("Task", "{\"subagent_type\":\"Explore\"}")))
          .as(mode.toString() + " tool alternative")
          .containsExactly("explore");
      assertThat(names(s, ok("Agent", "{\"subagent_type\":\"Plan\"}")))
          .as(mode.toString() + " not equal")
          .containsExactly("not-explore");
      assertThat(names(s, ok("Agent", "{\"prompt\":\"no type\"}")))
          .as(mode.toString() + " missing path matches neither")
          .containsExactly(PatternId.UNCLASSIFIED_NAME);
      assertThat(names(s, ok("Bash", "{\"command\":\"npm test\"}")))
          .as(mode.toString() + " regex operator")
          .containsExactly("npm");
    }
  }

  @Test
  void jsonPathOperatesOnToolAndInput() {
    PatternSet s = set(MatchMode.FIRST, def("bash-tool", Syntax.JSONPATH, "*", "$.tool == 'Bash'"));
    assertThat(names(s, ok("Bash", "{\"command\":\"ls\"}"))).containsExactly("bash-tool");
    assertThat(names(s, ok("Read", "{\"file_path\":\"a\"}")))
        .containsExactly(PatternId.UNCLASSIFIED_NAME);
  }

  // ---- Result filter, modes, priority ----------------------------------------------------

  @Test
  void resultFilterSelectsOutcomes() {
    PatternDef errorsOnly =
        new PatternDef(
            "bash-error", null, "Bash", Syntax.GLOB, "*", null, ResultFilter.ERROR, 0, true, 1);
    PatternSet s = set(MatchMode.FIRST, errorsOnly);
    assertThat(names(s, call("Bash", "{\"command\":\"x\"}", ToolCall.Status.ERROR)))
        .containsExactly("bash-error");
    assertThat(names(s, call("Bash", "{\"command\":\"x\"}", ToolCall.Status.OK)))
        .containsExactly(PatternId.UNCLASSIFIED_NAME);
  }

  @Test
  void firstModePicksHighestPriorityThenLowerName() {
    PatternDef generic =
        new PatternDef(
            "generic", null, "Bash", Syntax.GLOB, "*", null, ResultFilter.ANY, 0, true, 1);
    PatternDef specific =
        new PatternDef(
            "specific", null, "Bash", Syntax.GLOB, "git *", null, ResultFilter.ANY, 5, true, 1);
    String cmd = "{\"command\":\"git status\"}";

    assertThat(names(set(MatchMode.FIRST, generic, specific), ok("Bash", cmd)))
        .containsExactly("specific");
    assertThat(names(set(MatchMode.ALL, generic, specific), ok("Bash", cmd)))
        .containsExactly("specific", "generic");

    PatternDef b = PatternDef.of("b", Syntax.GLOB, "*");
    PatternDef a = PatternDef.of("a", Syntax.GLOB, "*");
    assertThat(names(set(MatchMode.FIRST, b, a), ok("Bash", cmd))).containsExactly("a");
  }

  @Test
  void orphanCallsAreUnclassified() {
    PatternSet s = set(MatchMode.FIRST, PatternDef.of("any", Syntax.GLOB, "*"));
    ToolCall orphan = call(null, "{}", ToolCall.Status.ORPHAN);
    assertThat(names(s, orphan)).containsExactly(PatternId.UNCLASSIFIED_NAME);
  }

  @Test
  void disabledPatternsAreIgnoredEvenWhenBroken() {
    PatternDef broken =
        new PatternDef(
            "off", null, "Bash", Syntax.REGEX, "(unclosed", null, ResultFilter.ANY, 0, false, 1);
    PatternSet s = set(MatchMode.FIRST, broken);
    assertThat(s.names()).isEmpty();
  }

  // ---- Validation ------------------------------------------------------------------------

  @Test
  void everyProblemIsReportedAtOnce() {
    PatternDef badRegex = def("bad-regex", Syntax.REGEX, "Bash", "(unclosed");
    PatternDef badRule = def("bad-rule", Syntax.RULE, "*", "Bash git");
    PatternDef emptyRule = def("empty-rule", Syntax.RULE, "*", "Bash()");
    PatternDef badPath = def("bad-path", Syntax.JSONPATH, "*", "$.input.x ~ 'a'");
    PatternDef recursive = def("recursive", Syntax.JSONPATH, "*", "$..x == 1");
    PatternDef filter = def("filter", Syntax.JSONPATH, "*", "$.input[?(@.a)] == 1");
    assertThatThrownBy(
            () -> set(MatchMode.FIRST, badRegex, badRule, emptyRule, badPath, recursive, filter))
        .isInstanceOfSatisfying(
            PatternException.class,
            e -> {
              assertThat(e.errors()).hasSize(6);
              assertThat(e.errors().stream().map(PatternError::pattern))
                  .containsExactlyInAnyOrder(
                      "bad-regex", "bad-rule", "empty-rule", "bad-path", "recursive", "filter");
              assertThat(e.errors()).allSatisfy(err -> assertThat(err.message()).isNotBlank());
            });
  }

  @Test
  void duplicateAndNamelessPatternsAreErrors() {
    assertThatThrownBy(
            () ->
                set(
                    MatchMode.FIRST,
                    PatternDef.of("same", Syntax.GLOB, "*"),
                    PatternDef.of("same", Syntax.GLOB, "*"),
                    PatternDef.of(" ", Syntax.GLOB, "*")))
        .isInstanceOfSatisfying(PatternException.class, e -> assertThat(e.errors()).hasSize(2));
  }

  @Test
  void emptyToolIsAnError() {
    assertThatThrownBy(() -> set(MatchMode.FIRST, def("no-tool", Syntax.GLOB, " ", "*")))
        .isInstanceOf(PatternException.class);
  }

  // ---- Micro-benchmark: 1M calls against 100 patterns ------------------------------------

  @Test
  void millionCallsAgainstHundredPatternsAreFast() {
    String[] tools = {
      "Bash", "Edit", "Read", "Grep", "Glob", "Agent", "mcp__jira__search", "WebFetch"
    };
    java.util.List<PatternDef> defs = new java.util.ArrayList<>();
    for (int i = 0; i < 100; i++) {
      String tool = tools[i % tools.length];
      String expr = tool.equals("Bash") ? "cmd" + i + " *" : "*";
      defs.add(
          new PatternDef(
              "p" + i, null, tool, Syntax.GLOB, expr, null, ResultFilter.ANY, i % 7, true, 1));
    }
    PatternSet s = PatternCompiler.compile(defs, MatchMode.FIRST);

    ToolCall[] calls = new ToolCall[1_000];
    for (int i = 0; i < calls.length; i++) {
      ObjectNode in = JSON.createObjectNode().put("command", "cmd" + (i % 150) + " x");
      calls[i] =
          new ToolCall(
              "t" + i,
              tools[i % tools.length],
              in,
              null,
              ToolCall.Status.OK,
              null,
              null,
              "e",
              null,
              null,
              null,
              null,
              null,
              null,
              null);
    }

    long start = System.nanoTime();
    int classified = 0;
    for (int i = 0; i < 1_000_000; i++) {
      PatternId id = s.match(calls[i % calls.length]).get(0);
      if (!id.equals(PatternId.UNCLASSIFIED)) {
        classified++;
      }
    }
    long ms = (System.nanoTime() - start) / 1_000_000;
    System.out.println(
        "E17 micro-bench: 1M calls x 100 patterns in " + ms + " ms, classified " + classified);
    assertThat(classified).isPositive();
    assertThat(ms).isLessThan(20_000);
  }
}
