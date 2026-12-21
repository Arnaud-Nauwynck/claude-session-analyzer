package ccsa.core.extract;

import java.time.Instant;

/**
 * One file read or scanned by one agent in a session (E05): the read and scanned events of E18,
 * folded per path. Rows where every event is a Bash heuristic are flagged, so the UI can hide them.
 *
 * @param sessionId the session id
 * @param agentId the subagent id, or null for the main agent
 * @param absPath the absolute path
 * @param repoRelPath the path relative to the repo root, or {@code (claude)} / {@code (external)}
 * @param readCount the number of read events (Read, NotebookRead, cat, head, ...)
 * @param scanCount the number of scanned events (Grep, Glob, LS, find, ...)
 * @param linesRequested the sum over the reads of the {@code limit} of the Read call, or of the
 *     whole-file line count when there is no limit; null when no read gave a count
 * @param firstTs the timestamp of the first event, or null
 * @param lastTs the timestamp of the last event, or null
 * @param exactEvents the events from tools
 * @param heuristicEvents the events from Bash heuristics
 * @param heuristicOnly true when every event is a Bash heuristic
 * @param toolUseId the tool use id of the first event
 * @param entryUuid the uuid of the entry holding the first event
 */
public record FileReadRow(
    String sessionId,
    String agentId,
    String absPath,
    String repoRelPath,
    long readCount,
    long scanCount,
    Long linesRequested,
    Instant firstTs,
    Instant lastTs,
    long exactEvents,
    long heuristicEvents,
    boolean heuristicOnly,
    String toolUseId,
    String entryUuid) {}
