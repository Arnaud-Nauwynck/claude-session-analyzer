package ccsa.core.extract;

import java.time.Instant;

/**
 * One file touched by a tool call (E18): one row per call and path and kind.
 *
 * @param toolUseId the tool use id
 * @param sessionId the session id
 * @param agentId the subagent id, or null for the main agent
 * @param absPath the absolute path
 * @param repoRelPath the path relative to the repo root, or {@code (claude)} / {@code (external)}
 * @param kind what happened to the file
 * @param source where the event comes from: the tool itself, a Bash heuristic, or ccsa-hook
 * @param tool the tool name, such as {@code Write} or {@code Bash}
 * @param confidence {@code EXACT} for tool inputs, outputs and hook capture, {@code HEURISTIC} for
 *     Bash heuristics
 * @param lines the number of lines read, or the matched-line count of a Grep content result; or
 *     null
 * @param linesAdded the lines added by an edit, or null
 * @param linesRemoved the lines removed by an edit, or null
 * @param partial true when Claude Code truncated the output the event came from
 * @param ts the timestamp of the call, or null
 * @param entryUuid the uuid of the entry holding the call
 */
public record FileEventRow(
    String toolUseId,
    String sessionId,
    String agentId,
    String absPath,
    String repoRelPath,
    Kind kind,
    Source source,
    String tool,
    Confidence confidence,
    Long lines,
    Long linesAdded,
    Long linesRemoved,
    boolean partial,
    Instant ts,
    String entryUuid) {

  /** An event without line counts. */
  FileEventRow(
      String toolUseId,
      String sessionId,
      String agentId,
      String absPath,
      String repoRelPath,
      Kind kind,
      Source source,
      String tool,
      Confidence confidence,
      boolean partial,
      Instant ts,
      String entryUuid) {
    this(
        toolUseId,
        sessionId,
        agentId,
        absPath,
        repoRelPath,
        kind,
        source,
        tool,
        confidence,
        null,
        null,
        null,
        partial,
        ts,
        entryUuid);
  }

  /** What happened to the file. */
  public enum Kind {
    SCANNED,
    READ,
    WRITTEN,
    DELETED
  }

  /** Where the event comes from. */
  public enum Source {
    TOOL,
    BASH_HEURISTIC,
    HOOK
  }

  /** How sure the event is. */
  public enum Confidence {
    EXACT,
    HEURISTIC
  }
}
