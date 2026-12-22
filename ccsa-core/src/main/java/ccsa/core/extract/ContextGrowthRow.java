package ccsa.core.extract;

import java.time.Instant;

/**
 * One row per assistant turn (E13): the context size the API saw for that turn, and how it moved
 * from the previous turn of the same agent.
 *
 * @param sessionId the session id
 * @param agentId the subagent id, or null for the main agent
 * @param entryUuid the uuid of the first entry of the turn
 * @param turn the turn number, 0-based, per agent, in tree order
 * @param ts the earliest timestamp of the turn, or null
 * @param messageId the {@code message.id} of the response
 * @param contextTokens input + cache read + cache creation tokens of the turn
 * @param delta {@code contextTokens} minus the previous turn's of the same agent; null for the
 *     first turn of an agent. Negative after a compaction.
 * @param compactionBefore true when a compact boundary precedes this turn since the previous turn
 *     of the same agent (or since the start of the session, for the first turn)
 */
public record ContextGrowthRow(
    String sessionId,
    String agentId,
    String entryUuid,
    int turn,
    Instant ts,
    String messageId,
    long contextTokens,
    Long delta,
    boolean compactionBefore) {}
