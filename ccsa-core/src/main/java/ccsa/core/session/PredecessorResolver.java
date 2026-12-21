package ccsa.core.session;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Finds the session that owns an entry uuid. Used when a resumed session's own file does not name
 * its predecessor (no foreign {@code sessionId} among its entries) and the predecessor's file is
 * not among the files given to {@link SessionAssembler}.
 *
 * <p>Implementations must be deterministic: the same uuid always maps to the same session.
 */
@FunctionalInterface
public interface PredecessorResolver {

  /** The session id owning the entry with this uuid, or null when it is not known. */
  String sessionIdOf(String uuid);

  /**
   * A resolver over the entries of the given files: each uuid maps to the {@code sessionId} its
   * entry carries. When a uuid occurs more than once with different session ids, the first
   * occurrence in the given order wins.
   */
  static PredecessorResolver inMemory(List<SourceFile> files) {
    Map<String, String> index = new HashMap<>();
    for (SourceFile f : files) {
      for (var e : f.entries()) {
        if (e.uuid() != null && e.sessionId() != null) {
          index.putIfAbsent(e.uuid(), e.sessionId());
        }
      }
    }
    return index::get;
  }
}
