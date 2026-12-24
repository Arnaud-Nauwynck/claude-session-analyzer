package ccsa.core.extract;

import ccsa.core.schema.Column;
import ccsa.core.schema.FilterType;
import java.time.Instant;
import java.util.List;

/**
 * One row per session (E01). Paths are absolute ({@code cwd}) and repo-relative to the repo root
 * ({@code repoRoot}). Token totals are deduplicated by {@code message.id}.
 *
 * @param sessionId the session id
 * @param project the encoded project directory name
 * @param cwd the first working directory of the session, or null
 * @param repoRoot the repo root of {@code cwd}, or null
 * @param gitBranch the git branch last seen on the main chain, or null
 * @param gitBranches the distinct git branches, sorted
 * @param start the earliest timestamp, or null
 * @param end the latest timestamp, or null
 * @param durationMs {@code end - start} in milliseconds, or null
 * @param models the distinct model names of all agents, sorted
 * @param turns the assistant turns of the main agent
 * @param userPrompts the user prompts of the main agent
 * @param toolCalls the tool calls of all agents (orphan results excluded)
 * @param title the latest {@code summary} entry, else the latest {@code ai-title} entry, else the
 *     first prompt's first line (at most 120 characters), or null
 * @param ccVersion the Claude Code version last seen on the main chain, or null
 * @param ccVersions the distinct Claude Code versions, sorted
 * @param isResumed true when the session was resumed or forked
 * @param parentSessionId the session it was resumed or forked from, or null
 * @param subagentCount the number of subagents
 * @param entryUuid the uuid of the first entry of the session
 * @param inputTokens input tokens, once per {@code message.id}
 * @param outputTokens output tokens, once per {@code message.id}
 * @param cacheReadTokens cache read tokens, once per {@code message.id}
 * @param cacheCreationTokens cache creation tokens, once per {@code message.id}
 * @param continuedInSessionId the session the conversation continued in, or null
 * @param sessionKind the {@code sessionKind} last seen on the main chain, such as {@code bg} for a
 *     background session, or null
 */
public record SessionSummaryRow(
    String sessionId,
    @Column(filter = FilterType.MULTI) String project,
    String cwd,
    String repoRoot,
    @Column(filter = FilterType.MULTI) String gitBranch,
    List<String> gitBranches,
    Instant start,
    Instant end,
    Long durationMs,
    @Column(filter = FilterType.MULTI) List<String> models,
    int turns,
    int userPrompts,
    int toolCalls,
    String title,
    String ccVersion,
    List<String> ccVersions,
    boolean isResumed,
    String parentSessionId,
    int subagentCount,
    String entryUuid,
    long inputTokens,
    long outputTokens,
    long cacheReadTokens,
    long cacheCreationTokens,
    String continuedInSessionId,
    @Column(filter = FilterType.MULTI) String sessionKind) {

  public SessionSummaryRow {
    gitBranches = List.copyOf(gitBranches);
    models = List.copyOf(models);
    ccVersions = List.copyOf(ccVersions);
  }
}
