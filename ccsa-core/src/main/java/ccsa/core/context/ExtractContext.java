package ccsa.core.context;

import ccsa.core.capture.CaptureLog;
import ccsa.core.extract.FileRule;
import ccsa.core.extract.PlanFile;
import ccsa.core.extract.RepoFileIndex;
import ccsa.core.extract.TodoFile;
import ccsa.core.pattern.PatternSet;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * Everything an extractor may consult besides the session itself. Carries no mutable state, so
 * output depends only on the inputs.
 *
 * @param repoRoots resolves a session cwd to its repo root (cached per cwd)
 * @param paths normalizes raw tool paths
 * @param patterns user-defined tool patterns; may be empty
 * @param clock fixed per run, so output never depends on wall-clock time
 * @param settings per-run switches
 * @param fileRules user-defined file-access rules (E18); may be empty
 * @param planFiles the {@code plans/*.md} files of the Claude config dir (E11); may be empty
 * @param todoFiles the {@code todos/*.json} files of the Claude config dir (E09 cross-check); may
 *     be empty
 * @param repoFiles the files and directories under a repo root, as absolute {@code /}-separated
 *     paths, by repo root (E18 scanner tokens); the default reads the disk, tests inject a fixed
 *     index so that output does not depend on the checkout
 * @param captures the hook capture log of a session, by session id (E15); empty by default
 */
public record ExtractContext(
    RepoRootResolver repoRoots,
    PathNormalizer paths,
    PatternSet patterns,
    Clock clock,
    ExtractSettings settings,
    List<FileRule> fileRules,
    List<PlanFile> planFiles,
    List<TodoFile> todoFiles,
    Function<String, Set<String>> repoFiles,
    Function<String, CaptureLog> captures) {

  public ExtractContext {
    Objects.requireNonNull(captures, "captures");
    Objects.requireNonNull(repoRoots, "repoRoots");
    Objects.requireNonNull(paths, "paths");
    Objects.requireNonNull(patterns, "patterns");
    Objects.requireNonNull(clock, "clock");
    Objects.requireNonNull(settings, "settings");
    fileRules = List.copyOf(fileRules);
    planFiles = List.copyOf(planFiles);
    todoFiles = List.copyOf(todoFiles);
    Objects.requireNonNull(repoFiles, "repoFiles");
  }

  /**
   * Builds a context with the cache-wrapped resolver, no patterns, and default settings.
   *
   * @param homeDir the home directory for {@code ~}
   * @param claudeConfigDir the Claude config directory
   * @param repoRoots the underlying resolver; wrapped in {@link CachingRepoRootResolver}
   * @param clock the fixed clock for this run
   */
  public static ExtractContext of(
      String homeDir, String claudeConfigDir, RepoRootResolver repoRoots, Clock clock) {
    return new ExtractContext(
        new CachingRepoRootResolver(repoRoots),
        new PathNormalizer(homeDir, claudeConfigDir),
        PatternSet.EMPTY,
        clock,
        ExtractSettings.DEFAULTS,
        List.of(),
        List.of(),
        List.of(),
        RepoFileIndex::of,
        sessionId -> CaptureLog.EMPTY);
  }

  /** The same context with the given user-defined patterns in place of the current ones. */
  public ExtractContext withPatterns(PatternSet newPatterns) {
    Builder b = new Builder(this);
    b.patterns = newPatterns;
    return b.build();
  }

  /** The same context with the given user-defined file-access rules in place of the current. */
  public ExtractContext withFileRules(List<FileRule> newFileRules) {
    Builder b = new Builder(this);
    b.fileRules = newFileRules;
    return b.build();
  }

  /** The same context with the given {@code plans/*.md} files in place of the current ones. */
  public ExtractContext withPlanFiles(List<PlanFile> newPlanFiles) {
    Builder b = new Builder(this);
    b.planFiles = newPlanFiles;
    return b.build();
  }

  /** The same context with the given {@code todos/*.json} files in place of the current ones. */
  public ExtractContext withTodoFiles(List<TodoFile> newTodoFiles) {
    Builder b = new Builder(this);
    b.todoFiles = newTodoFiles;
    return b.build();
  }

  /** The same context with the given repo file index in place of the current one. */
  public ExtractContext withRepoFiles(Function<String, Set<String>> newRepoFiles) {
    Builder b = new Builder(this);
    b.repoFiles = newRepoFiles;
    return b.build();
  }

  /** The same context with the given hook capture logs (E15), by session id. */
  public ExtractContext withCaptures(Function<String, CaptureLog> newCaptures) {
    Builder b = new Builder(this);
    b.captures = newCaptures;
    return b.build();
  }

  /** A copy of a context whose replaceable parts can be set before it is built. */
  private static final class Builder {
    private final ExtractContext base;
    private PatternSet patterns;
    private List<FileRule> fileRules;
    private List<PlanFile> planFiles;
    private List<TodoFile> todoFiles;
    private Function<String, Set<String>> repoFiles;
    private Function<String, CaptureLog> captures;

    Builder(ExtractContext base) {
      this.base = base;
      patterns = base.patterns;
      fileRules = base.fileRules;
      planFiles = base.planFiles;
      todoFiles = base.todoFiles;
      repoFiles = base.repoFiles;
      captures = base.captures;
    }

    ExtractContext build() {
      return new ExtractContext(
          base.repoRoots,
          base.paths,
          patterns,
          base.clock,
          base.settings,
          fileRules,
          planFiles,
          todoFiles,
          repoFiles,
          captures);
    }
  }

  /**
   * Normalizes a raw path from a tool call whose session cwd is {@code sessionCwd}. The repo root
   * is looked up for {@code sessionCwd} once and reused.
   */
  public NormalizedPath normalizePath(
      String raw, String toolCwd, String cdBase, String sessionCwd) {
    return paths.normalize(raw, toolCwd, cdBase, repoRoots.repoRoot(sessionCwd));
  }
}
