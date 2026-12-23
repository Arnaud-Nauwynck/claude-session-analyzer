package ccsa.cli;

import ccsa.core.capture.CaptureLog;
import ccsa.core.capture.CaptureReader;
import ccsa.core.context.ExtractContext;
import ccsa.core.context.FileSystemRepoRootResolver;
import ccsa.core.context.RepoRootResolver;
import ccsa.core.extract.PlanFile;
import ccsa.core.extract.PlanFileReader;
import ccsa.core.extract.RepoFileIndex;
import ccsa.core.extract.TodoFile;
import ccsa.core.extract.TodoFileReader;
import ccsa.store.Database;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/** Builds the extract context every command uses. */
final class CliContext {

  /**
   * How cwd values map to repo roots. Production uses the file system; tests replace it so the
   * output does not depend on the directories of the machine.
   */
  static RepoRootResolver repoRoots = new FileSystemRepoRootResolver();

  /**
   * The files under a repo root (E18 scanner tokens). Production reads the disk; tests replace it
   * so the output does not depend on the checkout.
   */
  static Function<String, Set<String>> repoFiles = RepoFileIndex::of;

  /**
   * The config directory as used to classify paths ({@code (claude)} versus {@code (external)}).
   * Null means the config directory of the run. Tests replace it to match a fixed context.
   */
  static String claudeConfigDirForPaths = null;

  /**
   * The ccsa-hook capture logs (E15), by default those of the ccsa home. Tests replace it so the
   * output does not depend on the home of the machine.
   */
  static Function<String, CaptureLog> captures =
      CaptureReader.directory(Database.defaultHome().resolve("capture"));

  private CliContext() {}

  /** The context for one run: the given config directory, a fixed clock and no wall time. */
  static ExtractContext forConfigDir(Path configDir) {
    return ExtractContext.of(
            System.getProperty("user.home"),
            claudeConfigDirForPaths != null ? claudeConfigDirForPaths : configDir.toString(),
            repoRoots,
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC))
        .withTodoFiles(todoFiles(configDir))
        .withPlanFiles(planFiles(configDir))
        .withRepoFiles(repoFiles)
        .withCaptures(captures);
  }

  /**
   * The {@code plans/} files of the config dir for E11. An unreadable directory only leaves the
   * plans unmatched, so it is reported on stderr and yields no files.
   */
  static List<PlanFile> planFiles(Path configDir) {
    try {
      return PlanFileReader.read(configDir);
    } catch (IOException e) {
      System.err.println("ccsa: cannot read plans/ of " + configDir + ": " + e.getMessage());
      return List.of();
    }
  }

  /**
   * The {@code todos/} files of the config dir for the E09 cross-check. An unreadable directory
   * only disables the cross-check, so it is reported on stderr and yields no files.
   */
  static List<TodoFile> todoFiles(Path configDir) {
    try {
      return TodoFileReader.read(configDir);
    } catch (IOException e) {
      System.err.println("ccsa: cannot read todos/ of " + configDir + ": " + e.getMessage());
      return List.of();
    }
  }
}
