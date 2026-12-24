package ccsa.core.session;

import ccsa.core.model.SourcePos;
import ccsa.core.model.ToolResultBlock;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;

/**
 * One tool call of a session: a {@code tool_use} paired with its {@code tool_result} by id.
 *
 * <p>A {@code tool_result} without a matching {@code tool_use} is kept as an {@link Status#ORPHAN}
 * call with a null {@code name} and {@code input}; so is a {@code tool_use} that never got a
 * result, unless a user interruption follows it ({@link Status#INTERRUPTED}).
 *
 * @param toolUseId the {@code tool_use} id (the result's {@code tool_use_id} for an orphan result)
 * @param name the tool name, or null for an orphan result
 * @param input the tool input, or null for an orphan result
 * @param result the result block, or null when there is none
 * @param status the outcome
 * @param latency the time from the {@code tool_use} entry to the result entry, or null
 * @param agentId the subagent the call belongs to, or null for the main agent
 * @param entryUuid the uuid of the entry holding the {@code tool_use}; for an orphan result, the
 *     uuid of the entry holding the result
 * @param resultEntryUuid the uuid of the entry holding the result, or null
 * @param assistantMessageId the {@code message.id} of the assistant response that made the call, or
 *     null
 * @param timestamp the timestamp of the {@code tool_use} entry, or null
 * @param resultTimestamp the timestamp of the result entry, or null
 * @param usePos the source position of the {@code tool_use} entry, or null
 * @param resultPos the source position of the result entry, or null
 * @param toolUseResult the top-level {@code toolUseResult} of the result entry, or null
 * @param cwd the working directory the call started in, or null
 */
public record ToolCall(
    String toolUseId,
    String name,
    JsonNode input,
    ToolResultBlock result,
    Status status,
    Duration latency,
    String agentId,
    String entryUuid,
    String resultEntryUuid,
    String assistantMessageId,
    Instant timestamp,
    Instant resultTimestamp,
    SourcePos usePos,
    SourcePos resultPos,
    JsonNode toolUseResult,
    String cwd) {

  /** A call with the given identity and outcome; everything not set is null. */
  public static Builder builder(String toolUseId, String name, Status status) {
    return new Builder(toolUseId, name, status);
  }

  /** A builder starting from this call. */
  public Builder toBuilder() {
    return builder(toolUseId, name, status)
        .input(input)
        .result(result)
        .latency(latency)
        .agentId(agentId)
        .entryUuid(entryUuid)
        .resultEntryUuid(resultEntryUuid)
        .assistantMessageId(assistantMessageId)
        .timestamp(timestamp)
        .resultTimestamp(resultTimestamp)
        .usePos(usePos)
        .resultPos(resultPos)
        .toolUseResult(toolUseResult)
        .cwd(cwd);
  }

  /** The directory the relative paths of this call start from: its own, else {@code fallback}. */
  public String cwdOr(String fallback) {
    return cwd == null || cwd.isBlank() ? fallback : cwd;
  }

  /** The outcome of a tool call. */
  public enum Status {
    /** The result arrived and is not an error. */
    OK,
    /** The result arrived with {@code is_error} true. */
    ERROR,
    /** The user interrupted the call, or rejected it (the result text says so). */
    INTERRUPTED,
    /** A {@code tool_use} without result and without interruption, or a result without call. */
    ORPHAN
  }

  /** This call with another status. */
  ToolCall withStatus(Status newStatus) {
    return toBuilder().status(newStatus).build();
  }

  /** Builds a {@link ToolCall} by naming the parts that are known. */
  public static final class Builder {
    private final String toolUseId;
    private final String name;
    private Status status;
    private JsonNode input;
    private ToolResultBlock result;
    private Duration latency;
    private String agentId;
    private String entryUuid;
    private String resultEntryUuid;
    private String assistantMessageId;
    private Instant timestamp;
    private Instant resultTimestamp;
    private SourcePos usePos;
    private SourcePos resultPos;
    private JsonNode toolUseResult;
    private String cwd;

    private Builder(String toolUseId, String name, Status status) {
      this.toolUseId = toolUseId;
      this.name = name;
      this.status = status;
    }

    public Builder status(Status value) {
      status = value;
      return this;
    }

    public Builder input(JsonNode value) {
      input = value;
      return this;
    }

    public Builder result(ToolResultBlock value) {
      result = value;
      return this;
    }

    public Builder latency(Duration value) {
      latency = value;
      return this;
    }

    public Builder agentId(String value) {
      agentId = value;
      return this;
    }

    public Builder entryUuid(String value) {
      entryUuid = value;
      return this;
    }

    public Builder resultEntryUuid(String value) {
      resultEntryUuid = value;
      return this;
    }

    public Builder assistantMessageId(String value) {
      assistantMessageId = value;
      return this;
    }

    public Builder timestamp(Instant value) {
      timestamp = value;
      return this;
    }

    public Builder resultTimestamp(Instant value) {
      resultTimestamp = value;
      return this;
    }

    public Builder usePos(SourcePos value) {
      usePos = value;
      return this;
    }

    public Builder resultPos(SourcePos value) {
      resultPos = value;
      return this;
    }

    public Builder toolUseResult(JsonNode value) {
      toolUseResult = value;
      return this;
    }

    public Builder cwd(String value) {
      cwd = value;
      return this;
    }

    public ToolCall build() {
      return new ToolCall(
          toolUseId,
          name,
          input,
          result,
          status,
          latency,
          agentId,
          entryUuid,
          resultEntryUuid,
          assistantMessageId,
          timestamp,
          resultTimestamp,
          usePos,
          resultPos,
          toolUseResult,
          cwd);
    }
  }
}
