package ccsa.core.extract;

import java.time.Instant;

/**
 * One plan submitted with {@code ExitPlanMode} (E11).
 *
 * @param sessionId the session id
 * @param agentId the subagent id, or null for the main agent
 * @param entryUuid the uuid of the entry holding the {@code ExitPlanMode} tool use
 * @param toolUseId the tool use id
 * @param ts the timestamp of the entry, or null
 * @param planText the {@code plan} input of the call, or null when the call carries none (the plan
 *     then lives only in a {@code plans/*.md} file)
 * @param accepted true when the call succeeded; false when the user rejected it, it was
 *     interrupted, it errored, or it never got a result
 * @param planFile the absolute path of the matched {@code plans/*.md} file, or null when none
 *     matches
 */
public record PlanRow(
    String sessionId,
    String agentId,
    String entryUuid,
    String toolUseId,
    Instant ts,
    String planText,
    boolean accepted,
    String planFile) {}
