package ccsa.core.extract;

import java.time.Instant;

/**
 * One row per assistant turn (E02): one API response, grouped by {@code message.id}. Token counts
 * are those of the response, counted once however many content-block entries it has.
 *
 * @param sessionId the session id
 * @param agentId the subagent id, or null for the main agent
 * @param messageId the {@code message.id} of the response
 * @param entryUuid the uuid of the first entry of the turn
 * @param model the model name, or null
 * @param index the turn number, 0-based, per agent, in tree order
 * @param ts the earliest timestamp of the turn, or null
 * @param inputTokens input tokens
 * @param outputTokens output tokens
 * @param cacheReadTokens cache read tokens
 * @param cacheCreationTokens cache creation tokens
 * @param contextTokens input + cache read + cache creation tokens
 */
public record AssistantTurnRow(
    String sessionId,
    String agentId,
    String messageId,
    String entryUuid,
    String model,
    int index,
    Instant ts,
    long inputTokens,
    long outputTokens,
    long cacheReadTokens,
    long cacheCreationTokens,
    long contextTokens) {}
