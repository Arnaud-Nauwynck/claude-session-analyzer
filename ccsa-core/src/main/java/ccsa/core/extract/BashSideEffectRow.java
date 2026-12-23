package ccsa.core.extract;

import ccsa.core.capture.CaptureLog.Op;
import ccsa.core.capture.CaptureLog.Scope;
import java.time.Instant;

/**
 * One file that a Bash command changed, as recorded by ccsa-hook (E15).
 *
 * @param sessionId the session id
 * @param agentId the subagent id, or null for the main agent or an unjoined row
 * @param toolUseId the Bash call; null for the session net change and for a change without an id
 *     that no call matches
 * @param entryUuid the uuid of the entry holding the call, or null when not joined
 * @param command the command of the call, or null for the session net change
 * @param absPath the absolute path
 * @param repoRelPath the path relative to the repo root, or {@code (claude)} / {@code (external)}
 * @param op what happened to the file
 * @param scope {@code CALL} for one Bash call, {@code SESSION} for the net change of the session
 * @param ts when the change was recorded
 */
public record BashSideEffectRow(
    String sessionId,
    String agentId,
    String toolUseId,
    String entryUuid,
    String command,
    String absPath,
    String repoRelPath,
    Op op,
    Scope scope,
    Instant ts) {}
