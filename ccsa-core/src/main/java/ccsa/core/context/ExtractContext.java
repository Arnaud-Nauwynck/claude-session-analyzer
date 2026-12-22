package ccsa.core.context;

import ccsa.core.extract.FileRule;
import ccsa.core.extract.PlanFile;
import ccsa.core.extract.TodoFile;
import ccsa.core.pattern.PatternSet;
import java.time.Clock;
import java.util.List;
import java.util.Objects;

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
 */
public record ExtractContext(
    RepoRootResolver repoRoots,
    PathNormalizer paths,
    PatternSet patterns,
    Clock clock,
    ExtractSettings settings,
    List<FileRule> fileRules,
    List<PlanFile> planFiles,
    List<TodoFile> todoFiles) {

  public ExtractContext {
    Objects.requireNonNull(repoRoots, "repoRoots");
    Objects.requireNonNull(paths, "paths");
    Objects.requireNonNull(patterns, "patterns");
    Objects.requireNonNull(clock, "clock");
    Objects.requireNonNull(settings, "settings");
    fileRules = List.copyOf(fileRules);
    planFiles = List.copyOf(planFiles);
    todoFiles = List.copyOf(todoFiles);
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
        List.of());
  }

  /** The same context with the given user-defined patterns in place of the current ones. */
  public ExtractContext withPatterns(PatternSet newPatterns) {
    return new ExtractContext(
        repoRoots, paths, newPatterns, clock, settings, fileRules, planFiles, todoFiles);
  }

  /** The same context with the given user-defined file-access rules in place of the current. */
  public ExtractContext withFileRules(List<FileRule> newFileRules) {
    return new ExtractContext(
        repoRoots, paths, patterns, clock, settings, newFileRules, planFiles, todoFiles);
  }

  /** The same context with the given {@code plans/*.md} files in place of the current ones. */
  public ExtractContext withPlanFiles(List<PlanFile> newPlanFiles) {
    return new ExtractContext(
        repoRoots, paths, patterns, clock, settings, fileRules, newPlanFiles, todoFiles);
  }

  /** The same context with the given {@code todos/*.json} files in place of the current ones. */
  public ExtractContext withTodoFiles(List<TodoFile> newTodoFiles) {
    return new ExtractContext(
        repoRoots, paths, patterns, clock, settings, fileRules, planFiles, newTodoFiles);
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
