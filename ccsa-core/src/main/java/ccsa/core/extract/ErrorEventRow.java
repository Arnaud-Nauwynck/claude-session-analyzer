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

  /** This event with the refusal details of its tool result. */
  ErrorEventRow withRefusal(Boolean askedLater, String reason) {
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
        askedLater,
        reason);
  }

  /** An event without API error or refusal details. */
  static ErrorEventRow of(
      String sessionId,
      String agentId,
      String entryUuid,
      String toolUseId,
      Instant ts,
      Kind kind,
      String tool,
      String messageHead) {
    return new ErrorEventRow(
        sessionId,
        agentId,
        entryUuid,
        toolUseId,
        ts,
        kind,
        tool,
        messageHead,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null);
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
