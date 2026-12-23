package ccsa.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HooksCommandTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static final String USER_SETTINGS =
      """
      {
        "model": "opus",
        "permissions": {"allow": ["Bash(ls:*)", "Read"]},
        "hooks": {
          "PreToolUse": [
            {"matcher": "Bash", "hooks": [{"type": "command", "command": "guard.sh"}]}
          ],
          "Stop": [{"hooks": [{"type": "command", "command": "ccsa-hook --mine | tee log"}]}]
        },
        "cleanupPeriodDays": 30
      }
      """;

  @TempDir Path dir;
  private Path settings;
  private Path hook;

  @BeforeEach
  void setUp() throws IOException {
    settings = dir.resolve("claude").resolve("settings.json");
    hook = binary(dir.resolve("bin"));
  }

  private static Path binary(Path folder) throws IOException {
    Path file = Files.createDirectories(folder).resolve("ccsa-hook");
    Files.writeString(file, "#!/bin/sh\n");
    assertThat(file.toFile().setExecutable(true)).isTrue();
    return file;
  }

  private int install(Path binary, String... more) {
    return run(List.of("hooks", "install", "--hook", binary.toString()), more);
  }

  private int uninstall(String... more) {
    return run(List.of("hooks", "uninstall"), more);
  }

  private int run(List<String> command, String... more) {
    List<String> args = new ArrayList<>(command);
    args.add("--config-dir");
    args.add(dir.resolve("claude").toString());
    args.addAll(List.of(more));
    return Main.run(args.toArray(String[]::new));
  }

  private void write(String content) throws IOException {
    Files.createDirectories(dir.resolve("claude"));
    Files.writeString(settings, content);
  }

  private List<Path> backups() throws IOException {
    try (Stream<Path> files = Files.list(dir.resolve("claude"))) {
      return files
          .filter(f -> f.toString().contains("settings.json.ccsa-backup-"))
          .sorted()
          .toList();
    }
  }

  private static List<String> commands(JsonNode json, String event) {
    List<String> commands = new ArrayList<>();
    for (JsonNode group : json.path("hooks").path(event)) {
      group.path("hooks").forEach(h -> commands.add(h.path("command").asText()));
    }
    return commands;
  }

  @Test
  void installTwiceChangesNothingMoreAndBacksUpTheOriginal() throws IOException {
    write(USER_SETTINGS);

    assertThat(install(hook)).isZero();
    String installed = Files.readString(settings);
    assertThat(install(hook)).isZero();

    assertThat(Files.readString(settings)).isEqualTo(installed);
    assertThat(backups()).hasSize(1);
    assertThat(Files.readString(backups().get(0))).isEqualTo(USER_SETTINGS);
    JsonNode json = MAPPER.readTree(installed);
    assertThat(commands(json, "PreToolUse")).containsExactly("guard.sh", hook.toString());
    for (String event :
        List.of("PostToolUse", "PostToolUseFailure", "SessionStart", "SessionEnd")) {
      assertThat(commands(json, event)).containsExactly(hook.toString());
    }
    assertThat(json.at("/hooks/PostToolUse/0/matcher").asText()).isEqualTo("Bash");
    assertThat(json.at("/hooks/SessionStart/0").has("matcher")).isFalse();
    // untouched keys keep their formatting
    assertThat(installed)
        .contains("\n  \"permissions\": {\"allow\": [\"Bash(ls:*)\", \"Read\"]},\n")
        .endsWith("\n  },\n  \"cleanupPeriodDays\": 30\n}\n");
  }

  @Test
  void uninstallRestoresTheOriginalSemantics() throws IOException {
    write(USER_SETTINGS);
    assertThat(install(hook)).isZero();

    assertThat(uninstall()).isZero();

    assertThat(MAPPER.readTree(Files.readString(settings)))
        .isEqualTo(MAPPER.readTree(USER_SETTINGS));
    assertThat(backups()).hasSize(2);
    assertThat(uninstall()).isZero();
    assertThat(backups()).hasSize(2);
  }

  @Test
  void uninstallRestoresTheExactTextWhenThereWereNoHooks() throws IOException {
    for (String original :
        List.of("{}", "{}\n", "{\n\t\"model\": \"opus\"\n}\n", "{\r\n  \"a\": [1.50]\r\n}")) {
      write(original);
      assertThat(install(hook)).isZero();
      assertThat(MAPPER.readTree(Files.readString(settings)).has("hooks")).isTrue();
      assertThat(uninstall()).isZero();
      assertThat(Files.readString(settings)).isEqualTo(original);
    }
  }

  @Test
  void removesAHooksKeyThatIsNotLast() throws IOException {
    assertThat(install(hook)).isZero();
    JsonNode json = MAPPER.readTree(Files.readString(settings));
    write("{\n  \"hooks\": " + json.get("hooks") + ",\n  \"model\": \"opus\"\n}\n");

    assertThat(uninstall()).isZero();

    assertThat(Files.readString(settings)).isEqualTo("{\n  \"model\": \"opus\"\n}\n");
  }

  @Test
  void createsAMissingFileWithoutBackup() throws IOException {
    assertThat(uninstall()).isZero();
    assertThat(settings).doesNotExist();

    assertThat(install(hook)).isZero();

    assertThat(commands(MAPPER.readTree(Files.readString(settings)), "SessionEnd"))
        .containsExactly(hook.toString());
    assertThat(backups()).isEmpty();
  }

  @Test
  void installReplacesTheEntriesOfAnotherLocation() throws IOException {
    assertThat(install(hook)).isZero();
    Path moved = binary(dir.resolve("it's here"));

    assertThat(install(moved)).isZero();

    String quoted = "'" + moved.toString().replace("'", "'\\''") + "'";
    assertThat(commands(MAPPER.readTree(Files.readString(settings)), "PreToolUse"))
        .containsExactly(quoted);
    assertThat(uninstall()).isZero();
    assertThat(Files.readString(settings)).isEqualTo("{}\n");
  }

  @Test
  void projectScopeEditsTheLocalSettingsOfTheProject() {
    Path project = dir.resolve("project");

    assertThat(install(hook, "--project", "--project-dir", project.toString())).isZero();

    assertThat(project.resolve(".claude/settings.local.json")).exists();
    assertThat(settings).doesNotExist();
  }

  @Test
  void dryRunPrintsTheDiffAndWritesNothing() throws IOException {
    write(USER_SETTINGS);
    PrintStream original = System.out;
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
    try {
      assertThat(install(hook, "--dry-run")).isZero();
    } finally {
      System.setOut(original);
    }

    assertThat(out.toString(StandardCharsets.UTF_8))
        .contains("@@ -")
        .contains("+    \"SessionEnd\": [");
    assertThat(Files.readString(settings)).isEqualTo(USER_SETTINGS);
    assertThat(backups()).isEmpty();
  }

  @Test
  void leavesUnusableFilesUntouched() throws IOException {
    for (String broken : List.of("{ nope", "[]", "{\"hooks\": []}", "{} {}")) {
      write(broken);
      assertThat(install(hook)).isEqualTo(1);
      assertThat(Files.readString(settings)).isEqualTo(broken);
    }
    assertThat(backups()).isEmpty();
  }

  @Test
  void refusesAMissingBinaryAndConflictingScopes() {
    assertThat(install(dir.resolve("nowhere/ccsa-hook"))).isEqualTo(1);
    assertThat(install(hook, "--user", "--project")).isEqualTo(2);
    assertThat(settings).doesNotExist();
  }
}
