package ccsa.core.extract;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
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

  private RepoFileIndex() {}

  /** The index of the tree under {@code repoRoot}; empty when the root cannot be read. */
  public static Set<String> of(String repoRoot) {
    Set<String> out = new HashSet<>();
    Path root = Path.of(repoRoot);
    if (!Files.isDirectory(root)) {
      return out;
    }
    try {
      Files.walkFileTree(
          root,
          new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
              if (!dir.equals(root) && SKIPPED_DIRS.contains(dir.getFileName().toString())) {
                return FileVisitResult.SKIP_SUBTREE;
              }
              out.add(text(dir));
              return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
              out.add(text(file));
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
