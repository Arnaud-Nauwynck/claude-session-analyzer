package ccsa.core.extract;

import java.time.Instant;

/**
 * One subagent of a session (E10), in tree order (depth first, siblings by start time then agent
 * id). Nested subagents have {@code depth} above 1.
 *
 * <p>Token counts sum the subagent's assistant turns, each {@code message.id} counted once, so the
 * subagents' totals plus the main agent's equal the session total.
 *
 * @param sessionId the session id
 * @param agentId the subagent id
 * @param entryUuid the uuid of the entry holding the spawning {@code tool_use}; when that call is
 *     unknown, the uuid of the subagent's first entry
 * @param parentToolUseId the {@code tool_use} id of the Agent/Task call that started the subagent,
 *     or null when unknown
 * @param parentAgentId the agent that made the spawning call, or null for the main agent
 * @param type the {@code subagent_type} of the spawning call, or null
 * @param description the {@code description} of the spawning call, or null
 * @param promptHead the first 300 characters of the {@code prompt} of the spawning call, or null
 * @param depth 1 for a subagent of the main agent, 2 for one of that subagent, and so on
 * @param path the agent ids from the top-level subagent down to this one, joined with {@code /}
 * @param start the earliest timestamp of the subagent's entries, or null
 * @param end the latest timestamp of the subagent's entries, or null
 * @param toolCount the tool calls of the subagent (orphan results excluded)
 * @param errorCount the tool calls of the subagent whose result is an error
 * @param inputTokens input tokens, once per {@code message.id}
 * @param outputTokens output tokens, once per {@code message.id}
 * @param cacheReadTokens cache read tokens, once per {@code message.id}
 * @param cacheCreationTokens cache creation tokens, once per {@code message.id}
 */
public record SubagentRow(
    String sessionId,
    String agentId,
    String entryUuid,
    String parentToolUseId,
    String parentAgentId,
    String type,
    String description,
    String promptHead,
    int depth,
    String path,
    Instant start,
    Instant end,
    int toolCount,
    int errorCount,
    long inputTokens,
    long outputTokens,
    long cacheReadTokens,
    long cacheCreationTokens) {}
