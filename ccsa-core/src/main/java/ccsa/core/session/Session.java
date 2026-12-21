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
 * @param resumed true when the main file starts with entries that belong to another session
 * @param parentSessionId the session the resumed entries belong to, or null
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
}
