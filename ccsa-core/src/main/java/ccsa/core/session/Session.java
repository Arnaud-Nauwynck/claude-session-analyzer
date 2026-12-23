package ccsa.core.session;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One assembled session: its entries in conversation (tree) order, the main chain, the subagents
 * and the resume information.
 *
 * @param id the session id (the main file's name without {@code .jsonl})
 * @param project the encoded project directory name of the main file
 * @param cwd the first working directory found in the entries, or null
 * @param gitBranches the distinct git branches, sorted
 * @param versions the distinct Claude Code versions, sorted
 * @param resumed true when the session was resumed or forked; see {@link SessionAssembler}
 * @param parentSessionId the session it was resumed or forked from, or null (also null when it was
 *     resumed in its own file)
 * @param continuedInSessionId the session the conversation continued in, or null
 * @param firstTimestamp the earliest entry timestamp, or null
 * @param lastTimestamp the latest entry timestamp, or null
 * @param entries every kept entry, in tree order; entries without a uuid come last
 * @param mainChain the uuids of the main conversation, from the root to the latest leaf
 * @param agents the subagents keyed by agent id, sorted by agent id
 */
public record Session(
    String id,
    String project,
    String cwd,
    List<String> gitBranches,
    List<String> versions,
    boolean resumed,
    String parentSessionId,
    String continuedInSessionId,
    Instant firstTimestamp,
    Instant lastTimestamp,
    List<SessionEntry> entries,
    List<String> mainChain,
    Map<String, Agent> agents) {

  public Session {
    gitBranches = List.copyOf(gitBranches);
    versions = List.copyOf(versions);
    entries = List.copyOf(entries);
    mainChain = List.copyOf(mainChain);
    agents = Collections.unmodifiableMap(new LinkedHashMap<>(agents));
  }

  /**
   * A human-readable project name: the last path segment of the real {@link #cwd()}, since the
   * encoded directory name is lossy. Falls back to the encoded directory name when there is no
   * usable cwd (null, blank, or the filesystem root).
   */
  public String displayName() {
    return displayNameOf(cwd, project);
  }

  /** The display name for a cwd, falling back to {@code encodedDir}; see {@link #displayName()}. */
  public static String displayNameOf(String cwd, String encodedDir) {
    String fallback = encodedDir == null ? "" : encodedDir;
    if (cwd == null) {
      return fallback;
    }
    String trimmed = cwd.strip();
    while (trimmed.length() > 1 && trimmed.endsWith("/")) {
      trimmed = trimmed.substring(0, trimmed.length() - 1);
    }
    int slash = trimmed.lastIndexOf('/');
    String last = slash < 0 ? trimmed : trimmed.substring(slash + 1);
    return last.isEmpty() ? fallback : last;
  }
}
