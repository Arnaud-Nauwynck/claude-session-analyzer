package ccsa.cli;

import ccsa.core.context.ExtractContext;
import ccsa.core.context.FileSystemRepoRootResolver;
import ccsa.core.context.RepoRootResolver;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

/** Builds the extract context every command uses. */
final class CliContext {

  /**
   * How cwd values map to repo roots. Production uses the file system; tests replace it so the
   * output does not depend on the directories of the machine.
   */
  static RepoRootResolver repoRoots = new FileSystemRepoRootResolver();

  /**
   * The config directory as used to classify paths ({@code (claude)} versus {@code (external)}).
   * Null means the config directory of the run. Tests replace it to match a fixed context.
   */
  static String claudeConfigDirForPaths = null;

  private CliContext() {}

  /** The context for one run: the given config directory, a fixed clock and no wall time. */
  static ExtractContext forConfigDir(Path configDir) {
    return ExtractContext.of(
        System.getProperty("user.home"),
        claudeConfigDirForPaths != null ? claudeConfigDirForPaths : configDir.toString(),
        repoRoots,
        Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
  }
}
