package ccsa.core.extract;

import java.time.Instant;

/**
 * One row per error or interruption of a session (E07). Sources, by kind: {@code TOOL_ERROR} a tool
 * result with {@code is_error}; {@code TOOL_REJECTED} a tool result the user rejected; {@code
 * USER_INTERRUPT} a user text saying the request was interrupted; {@code API_ERROR} an assistant
 * entry flagged {@code isApiErrorMessage} (or whose text starts with {@code API Error:}), or a
 * system entry whose subtype names an error; {@code ORPHAN_TOOL_USE} a tool use with no result.
 *
 * @param sessionId the session id
 * @param agentId the subagent id, or null for the main agent
 * @param entryUuid the uuid of the entry the event comes from
 * @param toolUseId the tool use id, or null when the event is not about a tool call
 * @param ts the timestamp of the entry, or null
 * @param kind the kind of event
 * @param tool the tool name when known, else null
 * @param messageHead the text of the event, single-lined and cut to 512 characters, or null
 * @param apiError the {@code apiError} code of an API error entry, such as {@code
 *     usage_limit_reached}, or null
 * @param apiErrorType the {@code apiErrorType} of the entry, or null
 * @param apiErrorStatus the HTTP status ({@code apiErrorStatus}), or null
 * @param limitKind {@code apiErrorParams.limit_kind}, such as {@code session}, or null
 * @param quotaType {@code quotaLimits.rateLimitType}, such as {@code five_hour}, or null
 * @param quotaResetsAt when the quota resets ({@code quotaLimits.resetsAt}), or null
 * @param failedResponseHadNoToolCall the flag of the same name, or null when absent
 * @param denialAskedLater {@code toolDenialAskedLater} of a denied tool result (the user is asked
 *     about the call when the turn ends), or null when absent
 * @param refusalReason why a tool call was refused: the result text without the fixed {@code
 *     toolRefusal.lead} and {@code toolRefusal.advice} around it, single-lined and cut, or null
 */
public record ErrorEventRow(
    String sessionId,
    String agentId,
    String entryUuid,
    String toolUseId,
    Instant ts,
    Kind kind,
    String tool,
    String messageHead,
    String apiError,
    String apiErrorType,
    Integer apiErrorStatus,
    String limitKind,
    String quotaType,
    Instant quotaResetsAt,
    Boolean failedResponseHadNoToolCall,
    Boolean denialAskedLater,
    String refusalReason) {

  /** An event of the given session and kind; everything not set is null. */
  static Builder builder(String sessionId, Kind kind) {
    return new Builder(sessionId, kind);
  }

  /** Builds an {@link ErrorEventRow} by naming the parts that are known. */
  static final class Builder {
    private final String sessionId;
    private final Kind kind;
    private String agentId;
    private String entryUuid;
    private String toolUseId;
    private Instant ts;
    private String tool;
    private String messageHead;
    private String apiError;
    private String apiErrorType;
    private Integer apiErrorStatus;
    private String limitKind;
    private String quotaType;
    private Instant quotaResetsAt;
    private Boolean failedResponseHadNoToolCall;
    private Boolean denialAskedLater;
    private String refusalReason;

    private Builder(String sessionId, Kind kind) {
      this.sessionId = sessionId;
      this.kind = kind;
    }

    Builder agentId(String value) {
      agentId = value;
      return this;
    }

    Builder entryUuid(String value) {
      entryUuid = value;
      return this;
    }

    Builder toolUseId(String value) {
      toolUseId = value;
      return this;
    }

    Builder ts(Instant value) {
      ts = value;
      return this;
    }

    Builder tool(String value) {
      tool = value;
      return this;
    }

    Builder messageHead(String value) {
      messageHead = value;
      return this;
    }

    Builder apiError(String value) {
      apiError = value;
      return this;
    }

    Builder apiErrorType(String value) {
      apiErrorType = value;
      return this;
    }

    Builder apiErrorStatus(Integer value) {
      apiErrorStatus = value;
      return this;
    }

    Builder limitKind(String value) {
      limitKind = value;
      return this;
    }

    Builder quotaType(String value) {
      quotaType = value;
      return this;
    }

    Builder quotaResetsAt(Instant value) {
      quotaResetsAt = value;
      return this;
    }

    Builder failedResponseHadNoToolCall(Boolean value) {
      failedResponseHadNoToolCall = value;
      return this;
    }

    Builder denialAskedLater(Boolean value) {
      denialAskedLater = value;
      return this;
    }

    Builder refusalReason(String value) {
      refusalReason = value;
      return this;
    }

    ErrorEventRow build() {
      return new ErrorEventRow(
          sessionId,
          agentId,
          entryUuid,
          toolUseId,
          ts,
          kind,
          tool,
          messageHead,
          apiError,
          apiErrorType,
          apiErrorStatus,
          limitKind,
          quotaType,
          quotaResetsAt,
          failedResponseHadNoToolCall,
          denialAskedLater,
          refusalReason);
    }
  }

  /** The kinds of error events. */
  public enum Kind {
    TOOL_ERROR,
    API_ERROR,
    USER_INTERRUPT,
    TOOL_REJECTED,
    ORPHAN_TOOL_USE
  }
}
