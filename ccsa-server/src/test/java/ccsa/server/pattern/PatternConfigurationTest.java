package ccsa.server.pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ccsa.core.pattern.PatternSet;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/** Loading of the pattern file by a real Spring Boot startup. */
class PatternConfigurationTest {

  private static final String VALID =
      """
      version: 1
      patterns:
        - name: my-git
          group: build
          syntax: RULE
          expression: "Bash(git*)"
          priority: 10
      """;

  /** Finds the configuration by component scan, as the server application will. */
  @SpringBootApplication
  static class TestApp {}

  @TempDir Path tmp;

  private static ConfigurableApplicationContext start(Path file) {
    return new SpringApplicationBuilder(TestApp.class)
        .web(WebApplicationType.NONE)
        .run("--" + PatternConfiguration.FILE_PROPERTY + "=" + file);
  }

  private Path write(String name, String text) throws Exception {
    Path file = tmp.resolve(name);
    Files.createDirectories(file.getParent());
    return Files.writeString(file, text, StandardCharsets.UTF_8);
  }

  /** Starts the server, expects it to fail, and returns what the user sees on the console. */
  private static String failedStartOutput(Path file) {
    PrintStream old = System.out;
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
    try {
      assertThatThrownBy(() -> start(file)).hasStackTraceContaining("PatternStartupException");
    } finally {
      System.setOut(old);
    }
    return out.toString(StandardCharsets.UTF_8);
  }

  @Test
  void validFileIsCompiledAtStartup() throws Exception {
    Path file = write("patterns.yaml", VALID);

    try (ConfigurableApplicationContext ctx = start(file)) {
      ServerPatterns loaded = ctx.getBean(ServerPatterns.class);
      assertThat(loaded.source()).contains(file);
      assertThat(loaded.patterns().names()).contains("my-git", "mcp-any");
      assertThat(loaded.patternsFor(List.of("mcp__jira__search")).names()).contains("mcp-jira");
    }
  }

  @Test
  void invalidFileStopsStartupAndShowsEveryError() throws Exception {
    Path file = write("patterns.yaml", "version: 1\nbogus: 1\nother: 2\n");

    assertThat(failedStartOutput(file))
        .contains("APPLICATION FAILED TO START")
        .contains(file.toString())
        .contains("unknown key bogus")
        .contains("unknown key other")
        .contains(PatternConfiguration.FILE_PROPERTY);
  }

  @Test
  void patternThatDoesNotCompileIsShownWithItsName() throws Exception {
    String invalid = VALID.replace("RULE", "REGEX").replace("Bash(git*)", "git(unclosed");
    Path file = write("patterns.yaml", invalid);

    assertThat(failedStartOutput(file))
        .contains("APPLICATION FAILED TO START")
        .contains("- my-git: ");
  }

  @Test
  void unreadableFileStopsStartup() {
    assertThat(failedStartOutput(tmp.resolve("missing.yaml")))
        .contains("APPLICATION FAILED TO START")
        .contains("cannot read the file");
  }

  @Test
  void nearestFileAboveTheStartDirectoryIsDiscovered() throws Exception {
    Path file = write(".ccsa/patterns.yaml", VALID);
    Path start = Files.createDirectories(tmp.resolve("a/b"));

    ServerPatterns loaded = ServerPatterns.load(null, start);

    assertThat(loaded.source()).contains(file);
    assertThat(loaded.patterns().names()).contains("my-git");
  }

  @Test
  void withoutAFileNoPatternsAreInEffect() {
    ServerPatterns loaded = ServerPatterns.load(null, tmp);

    assertThat(loaded.source()).isEmpty();
    assertThat(loaded.patterns()).isSameAs(PatternSet.EMPTY);
    assertThat(loaded.patternsFor(List.of("mcp__jira__search"))).isSameAs(PatternSet.EMPTY);
    assertThat(loaded.fileRules()).isEmpty();
  }

  @Test
  void fileRulesAreParsedAtLoad() throws Exception {
    Path file =
        write(
            "patterns.yaml",
            VALID
                + """
                fileRules:
                  - pattern: "mcp__jira__search(*)"
                    kind: read
                    from: input
                    field: "$.path"
                """);

    ServerPatterns loaded = ServerPatterns.load(file, tmp);

    assertThat(loaded.fileRules()).hasSize(1);
    assertThat(loaded.fileRules().get(0).pattern()).isEqualTo("mcp__jira__search(*)");
  }

  @Test
  void invalidFileRuleStopsStartup() throws Exception {
    Path file =
        write(
            "patterns.yaml",
            VALID
                + """
                fileRules:
                  - pattern: "mcp__jira__search(*)"
                    kind: sideways
                    from: input
                    field: "$.path"
                """);

    assertThatThrownBy(() -> ServerPatterns.load(file, tmp))
        .isInstanceOf(PatternStartupException.class)
        .hasMessageContaining("fileRules[0]");
  }
}
