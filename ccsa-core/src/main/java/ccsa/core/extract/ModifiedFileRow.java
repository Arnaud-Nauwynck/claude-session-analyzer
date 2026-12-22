package ccsa.core.extract;

import java.time.Instant;

/**
 * One modified file of one agent in a session (E04): the write and delete events of E18, folded per
 * path. Rows where every event is a Bash heuristic are flagged, so the UI can hide them.
 *
 * @param sessionId the session id
 * @param agentId the subagent id, or null for the main agent
 * @param absPath the absolute path
 * @param repoRelPath the path relative to the repo root, or {@code (claude)} / {@code (external)}
 * @param op {@code CREATE}, {@code UPDATE} or {@code DELETE}
 * @param editCount the number of successful writes
 * @param failed true when some write to the path failed
 * @param linesAdded the lines added by the successful writes
 * @param linesRemoved the lines removed by the successful writes
 * @param firstTs the timestamp of the first event, or null
 * @param lastTs the timestamp of the last event, or null
 * @param exactEvents the events from tools
 * @param heuristicEvents the events from Bash heuristics
 * @param heuristicOnly true when every event is a Bash heuristic
 * @param toolUseId the tool use id of the first event
 * @param entryUuid the uuid of the entry holding the first event
 */
public record ModifiedFileRow(
    String sessionId,
    String agentId,
    String absPath,
    String repoRelPath,
    Op op,
    long editCount,
    boolean failed,
    long linesAdded,
    long linesRemoved,
    Instant firstTs,
    Instant lastTs,
    long exactEvents,
    long heuristicEvents,
    boolean heuristicOnly,
    String toolUseId,
    String entryUuid) {

  /** What the session did to the file. */
  public enum Op {
    CREATE,
    UPDATE,
    DELETE
  }
}
