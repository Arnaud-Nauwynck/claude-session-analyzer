package ccsa.core.extract;

import ccsa.core.schema.Column;
import ccsa.core.session.ToolCall;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;

/**
 * One row per tool call (E03): a {@code tool_use} with its result, or an orphan result (E03 status
 * {@link ToolCall.Status#ORPHAN}, tool {@code (unknown)}).
 *
 * @param toolUseId the tool use id
 * @param sessionId the session id
 * @param agentId the subagent id, or null for the main agent
 * @param entryUuid the uuid of the entry holding the {@code tool_use}; for an orphan result, the
 *     entry holding the result
 * @param promptUuid the uuid of the last user prompt of the same agent before the call, or null
 * @param assistantMessageId the {@code message.id} of the response that made the call, or null
 * @param tool the tool name, or {@code (unknown)} for an orphan result
 * @param inputDigest a short, deterministic summary of the input, or null
 * @param input the tool input as JSON, or null for an orphan result
 * @param status the outcome
 * @param isError the {@code is_error} flag of the result
 * @param resultBytes the UTF-8 size of the result text, 0 when there is no result
 * @param errorHead the first 512 characters of the result when {@code isError}, else null
 * @param latencyMs the time from the call to its result in milliseconds, or null
 * @param ts the timestamp of the call, or of the orphan result
 * @param contentFormat the format of the content: shell for Bash, grep-prefix for Grep, the
 *     language of the file extension for Read, Edit, Write and NotebookEdit, else json
 * @param resultTruncated true when Claude Code replaced the output by a persisted-output reference
 * @param resultFile the name of the JSONL file holding the result, or null
 * @param resultByteOffset the byte offset of the result entry in that file, or -1
 * @param resultByteLength the byte length of the result entry in that file, or -1
 * @param filePath the absolute path of the file a file tool works on, or null
 * @param repoRelativePath the path of {@code filePath} relative to the repo root, or null
 */
public record ToolCallRow(
    String toolUseId,
    @Column(groupable = true) String sessionId,
    String agentId,
    String entryUuid,
    String promptUuid,
    String assistantMessageId,
    @Column(groupable = true) String tool,
    String inputDigest,
    JsonNode input,
    @Column(groupable = true) ToolCall.Status status,
    boolean isError,
    long resultBytes,
    String errorHead,
    Long latencyMs,
    Instant ts,
    String contentFormat,
    boolean resultTruncated,
    String resultFile,
    long resultByteOffset,
    int resultByteLength,
    String filePath,
    String repoRelativePath) {}
