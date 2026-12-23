package ccsa.core.extract;

import ccsa.core.session.ToolCall;
import java.time.Instant;
import java.util.List;

/**
 * One row per Bash tool call (E06). The write targets are a heuristic: they come from redirections
 * and from the destinations of a few commands ({@code sed -i}, {@code tee}, {@code mv}, {@code cp},
 * {@code rm}); side effects of scripts, hooks or programs are invisible.
 *
 * @param toolUseId the tool use id
 * @param sessionId the session id
 * @param agentId the subagent id, or null for the main agent
 * @param entryUuid the uuid of the entry holding the {@code tool_use}
 * @param ts the timestamp of the call, or null
 * @param command the command string, verbatim
 * @param description the {@code description} input field, or null
 * @param isError the {@code is_error} flag of the result
 * @param status the outcome
 * @param outputBytes the UTF-8 size of the result text, 0 when there is no result
 * @param latencyMs the time from the call to its result in milliseconds, or null
 * @param runInBackground the {@code run_in_background} input flag, false when absent
 * @param writeTargets the absolute paths the command probably writes, in order, distinct
 * @param repoRelativeWriteTargets the same paths relative to the repo root (null entries left out)
 * @param firstProgram the basename of the first word of the first pipeline stage, or null (also
 *     null when that is too long to be a program name)
 */
public record BashCallRow(
    String toolUseId,
    String sessionId,
    String agentId,
    String entryUuid,
    Instant ts,
    String command,
    String description,
    boolean isError,
    ToolCall.Status status,
    long outputBytes,
    Long latencyMs,
    boolean runInBackground,
    List<String> writeTargets,
    List<String> repoRelativeWriteTargets,
    String firstProgram) {

  public BashCallRow {
    writeTargets = List.copyOf(writeTargets);
    repoRelativeWriteTargets = List.copyOf(repoRelativeWriteTargets);
  }
}
