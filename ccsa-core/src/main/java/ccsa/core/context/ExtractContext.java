package ccsa.core.context;

import ccsa.core.pattern.PatternSet;
import java.time.Clock;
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
 */
public record ExtractContext(
    RepoRootResolver repoRoots,
    PathNormalizer paths,
    PatternSet patterns,
    Clock clock,
    ExtractSettings settings) {

  public ExtractContext {
    Objects.requireNonNull(repoRoots, "repoRoots");
    Objects.requireNonNull(paths, "paths");
    Objects.requireNonNull(patterns, "patterns");
    Objects.requireNonNull(clock, "clock");
    Objects.requireNonNull(settings, "settings");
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
        ExtractSettings.DEFAULTS);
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
