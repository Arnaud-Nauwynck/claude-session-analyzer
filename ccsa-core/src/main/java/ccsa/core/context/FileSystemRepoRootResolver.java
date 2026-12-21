package ccsa.core.context;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Walks up from {@code cwd} to the nearest directory that contains {@code .git} (a directory, or a
 * file as used by worktrees and submodules). Outside any repository the result is {@code cwd}.
 *
 * <p>The lookup reads the host filesystem, so it runs at index time and its results are stored.
 */
public final class FileSystemRepoRootResolver implements RepoRootResolver {

  @Override
  public String repoRoot(String cwd) {
    Path start = Path.of(PathNormalizer.canonical(cwd)).normalize();
    for (Path p = start; p != null; p = p.getParent()) {
      if (Files.exists(p.resolve(".git"))) {
        return text(p);
      }
    }
    return text(start);
  }

  private static String text(Path p) {
    return p.toString().replace('\\', '/');
  }
}
