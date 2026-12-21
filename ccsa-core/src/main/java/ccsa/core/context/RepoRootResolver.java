package ccsa.core.context;

/**
 * Finds the repository root for a working directory. Implementations are injected so tests can
 * avoid the filesystem.
 */
public interface RepoRootResolver {

  /**
   * Returns the repository root for {@code cwd}, as a canonical absolute path (see {@link
   * PathNormalizer}). When there is no enclosing repository, implementations return {@code cwd}
   * itself.
   */
  String repoRoot(String cwd);
}
