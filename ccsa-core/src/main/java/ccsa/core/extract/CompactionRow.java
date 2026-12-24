package ccsa.core.extract;

import ccsa.core.schema.Column;
import java.time.Instant;

/**
 * One row per compaction (E12), keyed on its {@code compact_boundary} system entry.
 *
 * @param sessionId the session id
 * @param agentId the subagent id, or null for the main agent
 * @param entryUuid the uuid of the {@code compact_boundary} entry
 * @param ts the timestamp of the boundary, or null
 * @param compactTrigger {@code compactMetadata.trigger}, e.g. {@code manual} or {@code auto}; or
 *     null
 * @param preTokens {@code compactMetadata.preTokens}: the context size before the compaction; or
 *     null
 * @param postTokens the context tokens of the next assistant turn of the same agent (the context
 *     after the compaction); null when no turn follows
 * @param summaryText the text of the compaction summary (the user entry flagged {@code
 *     isCompactSummary} that follows the boundary), or null
 */
public record CompactionRow(
    String sessionId,
    String agentId,
    String entryUuid,
    Instant ts,
    String compactTrigger,
    Long preTokens,
    Long postTokens,
    @Column(text = true) String summaryText) {}
