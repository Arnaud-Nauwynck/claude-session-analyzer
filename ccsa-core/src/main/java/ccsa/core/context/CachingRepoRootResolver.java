package ccsa.core.context;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Remembers each answer, so the delegate runs once per working directory. An index run creates one
 * instance per session, so each session's root is resolved once.
 */
public final class CachingRepoRootResolver implements RepoRootResolver {

  private final RepoRootResolver delegate;
  private final Map<String, String> cache = new ConcurrentHashMap<>();

  public CachingRepoRootResolver(RepoRootResolver delegate) {
    this.delegate = delegate;
  }

  @Override
  public String repoRoot(String cwd) {
    return cache.computeIfAbsent(cwd, delegate::repoRoot);
  }
}
