package ccsa.core.extract;

import java.time.Instant;

/**
 * The text of one assistant turn, for the full-text search (E16). Thinking blocks and tool calls
 * are not part of it.
 *
 * @param sessionId the session id
 * @param agentId the subagent id, or null for the main agent
 * @param entryUuid the uuid of the first entry of the turn that has text
 * @param ts the timestamp of that entry, or null
 * @param text the text blocks of the turn, verbatim, joined by newlines
 */
public record AssistantTextRow(
    String sessionId, String agentId, String entryUuid, Instant ts, String text) {}
