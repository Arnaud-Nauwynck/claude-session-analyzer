package ccsa.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

class HookTest {
  @TempDir Path tmp;
  private Path home;
  private Path repo;

  @BeforeEach
  void createDirectories() throws IOException {
    home = tmp.resolve("ccsa");
    repo = Files.createDirectory(tmp.resolve("repo")).toRealPath();
  }

  @Test
  void capturesCreatedModifiedAndDeletedFiles() throws Exception {
    initRepo();
    write("dirty.txt", "dirty before the call");
    write("untouched.txt", "untracked, not touched");

    hook("PreToolUse", "t1", repo);
    write("modified.txt", "new");
    write("dirty.txt", "dirty, changed again");
    write("new dir/créé.txt", "x");
    Files.delete(repo.resolve("deleted.txt"));
    hook("PostToolUse", "t1", repo);

    assertThat(changes("change"))
        .containsExactly(
            "deleted deleted.txt",
            "modified dirty.txt",
            "modified modified.txt",
            "created new dir/créé.txt");
    Map<?, ?> line = lines().get(0);
    assertThat(line.get("sessionId")).isEqualTo("s1");
    assertThat(line.get("toolUseId")).isEqualTo("t1");
    assertThat(line.get("cmd")).isEqualTo("make it");
    assertThat(line.get("path")).isEqualTo(repo.resolve("deleted.txt").toString());
    assertThat(line.get("ts")).isNotNull();
    Map<?, ?> timing = lines().get(lines().size() - 1);
    assertThat(timing.get("kind")).isEqualTo("timing");
    assertThat(timing.get("preMs")).isNotNull();
    assertThat(timing.get("postMs")).isNotNull();
  }

  @Test
  void seesChangesCommittedByTheCall() throws Exception {
    initRepo();
    write("kept.txt", "committed with unchanged content");
    write("modified.txt", "dirty, to be reverted");

    hook("PreToolUse", "t1", repo);
    write("modified.txt", "modified.txt");
    write("added.txt", "x");
    write("deleted.txt", "changed");
    git("add", "-A");
    git("commit", "-qm", "during the call");
    hook("PostToolUse", "t1", repo);

    assertThat(changes("change"))
        .containsExactly("created added.txt", "modified deleted.txt", "modified modified.txt");
  }

  @Test
  void stagingIsNotAChange() throws Exception {
    initRepo();
    write("new.txt", "x");
    hook("PreToolUse", "t1", repo);
    git("add", "-A");
    hook("PostToolUse", "t1", repo);

    assertThat(changes("change")).isEmpty();
  }

  @Test
  void keepsToTheDirectoryOfTheCallAndTheExcludeFile() throws Exception {
    initRepo();
    Path sub = Files.createDirectory(repo.resolve("sub"));
    Files.createDirectories(home.resolve("capture"));
    Files.writeString(home.resolve("capture/exclude"), "# noise\n**.log\n");

    hook("PreToolUse", null, sub);
    write("outside.txt", "x");
    write("sub/inside.txt", "x");
    write("sub/noise.log", "x");
    // the command changed directory
    hook("PostToolUse", null, repo);

    assertThat(changes("change")).containsExactly("created sub/inside.txt");
  }

  @Test
  void scansADirectoryWithoutGit() throws Exception {
    write("modified.txt", "old");
    write("deleted.txt", "old");
    write("same.txt", "old");

    hook("PreToolUse", "t1", repo);
    write("modified.txt", "newer");
    write("created.txt", "x");
    Files.delete(repo.resolve("deleted.txt"));
    hook("PostToolUseFailure", "t1", repo);

    assertThat(changes("change"))
        .containsExactly("created created.txt", "deleted deleted.txt", "modified modified.txt");
  }

  @Test
  void reportsTheNetChangeOfTheSession() throws Exception {
    initRepo();
    hook("SessionStart", null, repo);
    write("modified.txt", "committed during the session");
    git("commit", "-qam", "session");
    // compaction: the baseline stays
    hook("SessionStart", null, repo);
    write("background.txt", "x");
    hook("SessionEnd", null, repo);

    assertThat(changes("session-change"))
        .containsExactly("created background.txt", "modified modified.txt");
    assertThat(lines().get(0).get("startHead")).isNotEqualTo(lines().get(0).get("endHead"));
    assertThat(home.resolve("capture/state/s1")).doesNotExist();
  }

  @Test
  void logsErrorsInsteadOfFailing() throws Exception {
    Hook.run("not json", home);
    hook("PreToolUse", "t1", tmp.resolve("missing"));

    assertThat(Files.readString(home.resolve("capture/hook.log")))
        .contains("JsonParseException", "NoSuchFileException");
    assertThat(lines()).isEmpty();
  }

  /** {@code -Dccsa.hookbench=true}: the cost of one Bash call by number of dirty files. */
  @Test
  @EnabledIfSystemProperty(named = "ccsa.hookbench", matches = "true")
  void measuresTheCostOfDirtyFiles() throws Exception {
    initRepo();
    String content = "x".repeat(10 << 10);
    int written = 0;
    for (int dirty : new int[] {0, 100, 1_000, 5_000}) {
      for (; written < dirty; written++) {
        write("many/f" + written + ".txt", content);
      }
      long pre = 0;
      long post = 0;
      for (int run = 0; run < 8; run++) {
        long start = System.nanoTime();
        hook("PreToolUse", "t" + run, repo);
        long middle = System.nanoTime();
        hook("PostToolUse", "t" + run, repo);
        if (run >= 3) {
          pre += middle - start;
          post += System.nanoTime() - middle;
        }
      }
      System.out.printf(
          "HOOKBENCH dirty=%d x 10 KiB: pre=%d ms post=%d ms%n",
          dirty, pre / 5_000_000, post / 5_000_000);
    }
  }

  private void hook(String event, String toolUseId, Path cwd) throws IOException {
    Map<String, Object> input = new LinkedHashMap<>();
    input.put("session_id", "s1");
    input.put("hook_event_name", event);
    input.put("cwd", cwd.toString());
    input.put("tool_name", "Bash");
    input.put("tool_input", Map.of("command", "make it"));
    if (toolUseId != null) {
      input.put("tool_use_id", toolUseId);
    }
    Hook.run(Json.write(input), home);
  }

  private List<Map<?, ?>> lines() {
    Path log = home.resolve("capture/s1.jsonl");
    List<Map<?, ?>> lines = new ArrayList<>();
    if (Files.exists(log)) {
      try (Stream<String> text = Files.lines(log)) {
        for (String line : text.toList()) {
          lines.add(Json.parseObject(line));
        }
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
    return lines;
  }

  private List<String> changes(String kind) {
    return lines().stream()
        .filter(l -> kind.equals(l.get("kind")))
        .map(l -> l.get("op") + " " + l.get("relPath"))
        .toList();
  }

  private void write(String path, String content) throws IOException {
    Path file = repo.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, content, StandardCharsets.UTF_8);
  }

  private void initRepo() throws Exception {
    git("init", "-q");
    for (String name : List.of("modified.txt", "deleted.txt", "dirty.txt", "kept.txt")) {
      write(name, name);
    }
    git("add", "-A");
    git("commit", "-qm", "initial");
  }

  private void git(String... args) throws Exception {
    List<String> command =
        new ArrayList<>(
            List.of(
                "git",
                "-C",
                repo.toString(),
                "-c",
                "user.name=test",
                "-c",
                "user.email=test@example.invalid",
                "-c",
                "commit.gpgsign=false",
                "-c",
                "core.hooksPath=/dev/null"));
    command.addAll(List.of(args));
    Process process = new ProcessBuilder(command).inheritIO().start();
    assertThat(process.waitFor()).isZero();
  }
}
