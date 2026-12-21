package ccsa.core.session;

import ccsa.core.model.ContentBlock;
import ccsa.core.model.TokenUsage;
import java.time.Instant;
import java.util.List;

/**
 * One API response of an agent. Claude Code writes one assistant line per content block, all with
 * the same {@code message.id} and the same {@code usage}; this groups them.
 *
 * @param messageId the {@code message.id}, or null when the entries have none
 * @param agentId the subagent id, or null for the main agent
 * @param index the turn number, 0-based, in tree order per agent
 * @param model the model name, or null
 * @param entries the assistant entries of the response, in tree order
 * @param blocks the content blocks of all the entries, in order
 * @param usage the token usage, taken once from the first entry
 * @param toolCalls the tool calls made by this response, in order
 * @param firstTimestamp the earliest entry timestamp, or null
 * @param lastTimestamp the latest entry timestamp, or null
 */
public record AssistantTurn(
    String messageId,
    String agentId,
    int index,
    String model,
    List<SessionEntry> entries,
    List<ContentBlock> blocks,
    TokenUsage usage,
    List<ToolCall> toolCalls,
    Instant firstTimestamp,
    Instant lastTimestamp) {

  public AssistantTurn {
    entries = List.copyOf(entries);
    blocks = List.copyOf(blocks);
    toolCalls = List.copyOf(toolCalls);
  }

  /** The context tokens of this turn: input, cache read and cache creation. */
  public long contextTokens() {
    return usage.input() + usage.cacheRead() + usage.cacheCreation();
  }
}
