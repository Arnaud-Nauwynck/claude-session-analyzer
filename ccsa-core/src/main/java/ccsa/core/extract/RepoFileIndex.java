package ccsa.core.extract;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;

/**
 * The files and directories under a repository root, as {@code /}-separated absolute paths. Read
 * once per repository and run, at index time, so that E18 can keep only the Bash scanner tokens
 * that name an existing path. A root that is not on this host yields an empty index.
 *
 * <p>{@code .git}, {@code node_modules} and {@code target} are not entered.
 */
public final class RepoFileIndex {

  private static final Set<String> SKIPPED_DIRS = Set.of(".git", "node_modules", "target");

  /** The most paths one index holds; the walk stops there. */
  private static final int MAX_PATHS = 200_000;

  /** The longest one walk takes. */
  private static final Duration MAX_TIME = Duration.ofSeconds(5);

  private RepoFileIndex() {}

  /**
   * The index of the tree under {@code repoRoot}; empty when the root cannot be read, and for the
   * home directory and a file system root, which are no repository: a session started there would
   * otherwise walk everything. A very large tree is indexed in part.
   */
  public static Set<String> of(String repoRoot) {
    return of(repoRoot, System.getProperty("user.home"), MAX_PATHS, MAX_TIME);
  }

  static Set<String> of(String repoRoot, String home, int maxPaths, Duration maxTime) {
    Set<String> out = new HashSet<>();
    Path root = Path.of(repoRoot);
    if (!Files.isDirectory(root)
        || root.getParent() == null
        || home != null && root.equals(Path.of(home))) {
      return out;
    }
    long deadline = System.nanoTime() + maxTime.toNanos();
    try {
      Files.walkFileTree(
          root,
          new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
              if (!dir.equals(root) && SKIPPED_DIRS.contains(dir.getFileName().toString())) {
                return FileVisitResult.SKIP_SUBTREE;
              }
              return add(dir);
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
              return add(file);
            }

            private FileVisitResult add(Path p) {
              if (out.size() >= maxPaths || System.nanoTime() - deadline > 0) {
                return FileVisitResult.TERMINATE;
              }
              out.add(text(p));
              return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
              return FileVisitResult.CONTINUE;
            }
          });
    } catch (IOException e) {
      // An unreadable tree leaves whatever was indexed so far.
    }
    return out;
  }

  private static String text(Path p) {
    return p.toString().replace('\\', '/');
  }
}
