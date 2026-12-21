package ccsa.core.context;

/**
 * A path from a tool call, normalized and classified.
 *
 * @param absolute canonical absolute path, with {@code /} separators and {@code .}/{@code ..}
 *     resolved
 * @param repoRelative path relative to the repo root; {@code (claude)/...} under the Claude config
 *     directory; {@code (external)/...} outside the repo
 * @param root which root the path falls under
 */
public record NormalizedPath(String absolute, String repoRelative, Root root) {

  /** The root a path falls under. */
  public enum Root {
    REPO,
    CLAUDE,
    EXTERNAL
  }
}
