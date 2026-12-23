package ccsa.cli;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.regex.Pattern;
import picocli.CommandLine;
import picocli.CommandLine.ArgGroup;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * {@code ccsa hooks}: registers {@code ccsa-hook} in a Claude Code settings file. This is the only
 * place ccsa writes under the Claude config directory, and only on an explicit command, after a
 * backup.
 *
 * <p>{@code --user} (default) edits {@code <config dir>/settings.json}; {@code --project} edits
 * {@code <project>/.claude/settings.local.json}, not the shared {@code settings.json}, because the
 * path of the binary is specific to the machine. Exit codes: 0 success; 1 failure (the file is left
 * untouched). Usage errors exit 2 (picocli).
 */
@Command(
    name = "hooks",
    mixinStandardHelpOptions = true,
    description = "Install or uninstall the ccsa-hook capture hooks in Claude Code settings.",
    subcommands = {HooksCommand.Install.class, HooksCommand.Uninstall.class})
final class HooksCommand implements Callable<Integer> {

  static final int EXIT_OK = 0;
  static final int EXIT_FAILURE = 1;

  private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

  @Override
  public Integer call() {
    CommandLine.usage(this, System.out);
    return EXIT_OK;
  }

  /** The mutually exclusive choice of settings file. */
  static final class Scope {
    @Option(names = "--user", description = "the user settings.json (default)")
    boolean user;

    @Option(names = "--project", description = "the project's .claude/settings.local.json")
    boolean project;
  }

  /** The options and file handling shared by install and uninstall. */
  abstract static class Edit implements Callable<Integer> {

    @ArgGroup Scope scope;

    @Option(
        names = "--config-dir",
        paramLabel = "DIR",
        description = "Claude config directory (default: $CLAUDE_CONFIG_DIR, else ~/.claude)")
    Path configDir;

    @Option(
        names = "--project-dir",
        paramLabel = "DIR",
        description = "project directory for --project (default: the current directory)")
    Path projectDir;

    @Option(names = "--dry-run", description = "print the changes without writing anything")
    boolean dryRun;

    abstract String name();

    abstract String edit(String text) throws IOException;

    @Override
    public Integer call() {
      Path file = settingsFile();
      try {
        boolean exists = Files.exists(file);
        String content = exists ? Files.readString(file) : "";
        String bom = content.startsWith("\uFEFF") ? "\uFEFF" : "";
        String text = content.substring(bom.length());
        String updated = edit(text);
        if (updated.equals(text)) {
          System.out.println(name() + ": " + file + " is up to date, nothing to do");
        } else if (dryRun) {
          System.out.print(diff(file, text, updated));
        } else {
          if (exists) {
            System.out.println(name() + ": backup " + backup(file));
          }
          write(file, bom + updated);
          System.out.println(name() + ": updated " + file);
        }
        return EXIT_OK;
      } catch (IOException e) {
        System.err.println(name() + ": " + file + ": " + e.getMessage());
        return EXIT_FAILURE;
      }
    }

    private Path settingsFile() {
      if (scope != null && scope.project) {
        Path project = projectDir != null ? projectDir : Path.of("");
        return project.toAbsolutePath().resolve(".claude").resolve("settings.local.json");
      }
      Path dir = configDir;
      if (dir == null) {
        String env = System.getenv("CLAUDE_CONFIG_DIR");
        dir =
            env == null || env.isBlank()
                ? Path.of(System.getProperty("user.home"), ".claude")
                : Path.of(env);
      }
      return dir.toAbsolutePath().resolve("settings.json");
    }
  }

  private static Path backup(Path file) throws IOException {
    String base =
        file.getFileName()
            + ".ccsa-backup-"
            + LocalDateTime.now(ZoneId.systemDefault()).format(TIMESTAMP);
    for (int n = 1; ; n++) {
      Path target = file.resolveSibling(n == 1 ? base : base + "-" + n);
      try {
        return Files.copy(file, target, StandardCopyOption.COPY_ATTRIBUTES);
      } catch (FileAlreadyExistsException e) {
        // two edits within a second: keep both backups
      }
    }
  }

  /** Replaces the file in one step, keeping its permissions and a symbolic link to it. */
  private static void write(Path file, String content) throws IOException {
    boolean exists = Files.exists(file);
    Path target = exists ? file.toRealPath() : file;
    Files.createDirectories(target.resolveSibling(""));
    Path tmp = target.resolveSibling(target.getFileName() + ".ccsa-tmp");
    try {
      if (exists) {
        Files.copy(
            target, tmp, StandardCopyOption.COPY_ATTRIBUTES, StandardCopyOption.REPLACE_EXISTING);
      }
      Files.write(tmp, content.getBytes(StandardCharsets.UTF_8));
      Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
    } finally {
      Files.deleteIfExists(tmp);
    }
  }

  /** A unified diff of one hunk, spanning from the first to the last changed line. */
  private static String diff(Path file, String before, String after) {
    List<String> old = before.lines().toList();
    List<String> now = after.lines().toList();
    int common = Math.min(old.size(), now.size());
    int head = 0;
    while (head < common && old.get(head).equals(now.get(head))) {
      head++;
    }
    int tail = 0;
    while (tail < common - head
        && old.get(old.size() - 1 - tail).equals(now.get(now.size() - 1 - tail))) {
      tail++;
    }
    int from = Math.max(0, head - 3);
    int trailing = Math.min(3, tail);
    int oldCount = old.size() - tail + trailing - from;
    int newCount = now.size() - tail + trailing - from;
    List<String> out = new ArrayList<>();
    out.add("--- " + file);
    out.add("+++ " + file);
    out.add(
        "@@ -"
            + (oldCount == 0 ? from : from + 1)
            + ","
            + oldCount
            + " +"
            + (from + 1)
            + ","
            + newCount
            + " @@");
    old.subList(from, head).forEach(line -> out.add(" " + line));
    old.subList(head, old.size() - tail).forEach(line -> out.add("-" + line));
    now.subList(head, now.size() - tail).forEach(line -> out.add("+" + line));
    old.subList(old.size() - tail, old.size() - tail + trailing)
        .forEach(line -> out.add(" " + line));
    return String.join("\n", out) + "\n";
  }

  /** {@code ccsa hooks install}. */
  @Command(
      name = "install",
      mixinStandardHelpOptions = true,
      description =
          "Register ccsa-hook for Bash tool use and session start/end. Keeps other settings and"
              + " backs up the file first. Exit codes: 0 done, 1 failure.")
  static final class Install extends Edit {

    @Option(
        names = "--hook",
        paramLabel = "FILE",
        description = "the ccsa-hook binary (default: ccsa-hook on the PATH)")
    Path hook;

    @Override
    String name() {
      return "ccsa hooks install";
    }

    @Override
    String edit(String text) throws IOException {
      return HooksSettings.install(text, binary().toString());
    }

    private Path binary() throws IOException {
      Path binary = hook != null ? hook : onPath();
      Path fileName = binary.getFileName();
      if (fileName == null || !HooksSettings.isHookName(fileName.toString())) {
        throw new IOException("the hook binary must be named ccsa-hook: " + binary);
      }
      if (!Files.isRegularFile(binary) || !Files.isExecutable(binary)) {
        throw new IOException("not an executable file: " + binary);
      }
      return binary.toAbsolutePath().normalize();
    }

    private static Path onPath() throws IOException {
      String path = System.getenv("PATH");
      for (String dir : (path == null ? "" : path).split(Pattern.quote(File.pathSeparator), -1)) {
        for (String candidate : new String[] {"ccsa-hook", "ccsa-hook.exe"}) {
          if (!dir.isEmpty() && Files.isExecutable(Path.of(dir, candidate))) {
            return Path.of(dir, candidate);
          }
        }
      }
      throw new IOException("ccsa-hook is not on the PATH, give its location with --hook");
    }
  }

  /** {@code ccsa hooks uninstall}. */
  @Command(
      name = "uninstall",
      mixinStandardHelpOptions = true,
      description =
          "Remove the ccsa-hook entries, and nothing else. Backs up the file first. Exit codes: 0"
              + " done, 1 failure.")
  static final class Uninstall extends Edit {

    @Override
    String name() {
      return "ccsa hooks uninstall";
    }

    @Override
    String edit(String text) throws IOException {
      return HooksSettings.uninstall(text);
    }
  }
}
