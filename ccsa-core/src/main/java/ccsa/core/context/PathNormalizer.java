package ccsa.core.context;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Pure string logic that turns a raw path from a tool call into a canonical absolute path and a
 * repo-relative path. It never touches the filesystem; only {@link RepoRootResolver} does.
 *
 * <p>Canonical form: {@code /} separators; {@code .} and {@code ..} resolved (never above {@code
 * /}); no trailing slash; Windows drive paths {@code C:\x} mapped to WSL form {@code /mnt/c/x}, so
 * both spellings of one file compare equal.
 */
public final class PathNormalizer {

  static final String CLAUDE_ROOT = "(claude)";
  static final String EXTERNAL_ROOT = "(external)";

  private final String home;
  private final String claudeDir;

  /**
   * @param homeDir the home directory for {@code ~} expansion, or null to leave {@code ~} literal
   * @param claudeConfigDir the Claude config directory (typically {@code ~/.claude}), or null
   */
  public PathNormalizer(String homeDir, String claudeConfigDir) {
    this.home = homeDir == null ? null : absoluteCanonical(homeDir, null);
    this.claudeDir = claudeConfigDir == null ? null : absoluteCanonical(claudeConfigDir, home);
  }

  /**
   * Normalizes {@code raw} as seen from a tool call.
   *
   * @param raw the path as written in the tool input or output (must not be blank)
   * @param cwd the working directory of the tool call (absolute)
   * @param cdBase the base set by a preceding {@code cd} in the same shell command, or null; it is
   *     resolved against {@code cwd}
   * @param repoRoot the repo root from {@link RepoRootResolver}, or null if unknown
   */
  public NormalizedPath normalize(String raw, String cwd, String cdBase, String repoRoot) {
    if (raw == null || raw.isBlank()) {
      throw new IllegalArgumentException("empty path");
    }
    String abs = resolveAbsolute(raw, cwd, cdBase);
    String repo = repoRoot == null ? null : absoluteCanonical(repoRoot, home);
    return classify(abs, repo);
  }

  /** Canonical form of a path, without resolving it against anything. */
  static String canonical(String p) {
    String s = p.replace('\\', '/');
    if (s.length() >= 2
        && Character.isLetter(s.charAt(0))
        && s.charAt(1) == ':'
        && (s.length() == 2 || s.charAt(2) == '/')) {
      s = "/mnt/" + Character.toLowerCase(s.charAt(0)) + s.substring(2);
    }
    return s;
  }

  private String resolveAbsolute(String raw, String cwd, String cdBase) {
    String r = canonical(raw);
    if (home != null && (r.equals("~") || r.startsWith("~/"))) {
      r = home + r.substring(1);
    }
    if (isAbsolute(r)) {
      return normalizeSegments(r);
    }
    String base =
        cdBase == null || cdBase.isBlank()
            ? absoluteCanonical(cwd, home)
            : resolveAbsolute(cdBase, cwd, null);
    return normalizeSegments(base + "/" + r);
  }

  private NormalizedPath classify(String abs, String repo) {
    if (claudeDir != null && within(abs, claudeDir)) {
      String rest = suffix(abs, claudeDir);
      return new NormalizedPath(
          abs, rest.isEmpty() ? CLAUDE_ROOT : CLAUDE_ROOT + "/" + rest, NormalizedPath.Root.CLAUDE);
    }
    if (repo != null && within(abs, repo)) {
      String rest = suffix(abs, repo);
      return new NormalizedPath(abs, rest.isEmpty() ? "." : rest, NormalizedPath.Root.REPO);
    }
    return new NormalizedPath(abs, EXTERNAL_ROOT + abs, NormalizedPath.Root.EXTERNAL);
  }

  private static String absoluteCanonical(String p, String home) {
    String c = canonical(p);
    if (home != null && (c.equals("~") || c.startsWith("~/"))) {
      c = home + c.substring(1);
    }
    if (!isAbsolute(c)) {
      throw new IllegalArgumentException("expected an absolute path: " + p);
    }
    return normalizeSegments(c);
  }

  private static boolean isAbsolute(String c) {
    return c.startsWith("/");
  }

  private static boolean within(String abs, String root) {
    return abs.equals(root) || abs.startsWith(prefix(root));
  }

  /** The part of {@code abs} below {@code root}, without a leading slash; "" if equal. */
  private static String suffix(String abs, String root) {
    return abs.equals(root) ? "" : abs.substring(prefix(root).length());
  }

  private static String prefix(String root) {
    return root.endsWith("/") ? root : root + "/";
  }

  /** Resolves {@code .} and {@code ..} in an absolute path. Empty segments are dropped. */
  static String normalizeSegments(String abs) {
    Deque<String> stack = new ArrayDeque<>();
    for (String seg : abs.split("/")) {
      if (seg.isEmpty() || seg.equals(".")) {
        continue;
      }
      if (seg.equals("..")) {
        if (!stack.isEmpty()) {
          stack.removeLast();
        }
      } else {
        stack.addLast(seg);
      }
    }
    if (stack.isEmpty()) {
      return "/";
    }
    return "/" + String.join("/", stack);
  }
}
