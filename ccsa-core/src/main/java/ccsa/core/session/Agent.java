package ccsa.core.session;

/**
 * A subagent of a session.
 *
 * @param agentId the agent id (from the file name {@code agent-<id>.jsonl})
 * @param parentToolUseId the {@code tool_use} id of the call that started the agent, or null when
 *     it cannot be determined
 * @param entryCount the number of entries of this agent
 */
public record Agent(String agentId, String parentToolUseId, int entryCount) {}
